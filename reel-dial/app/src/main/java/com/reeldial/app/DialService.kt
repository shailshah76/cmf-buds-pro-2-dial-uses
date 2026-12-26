package com.reeldial.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioTrack
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.KeyEvent

/**
 * Reads the dial. Only runs while Reel Dial is on, Instagram is open and the buds are connected;
 * the rest of the time the dial goes to Android as if this app wasn't installed.
 *
 * Presses arrive as media buttons. Android gives those to the app that is playing audio and has
 * a media session, so this holds a session and plays silence. It doesn't take audio focus, so
 * the reel's own sound carries on.
 *
 * Turns arrive as volume changes. Android's own notice of those can be half a second late, so
 * this checks the volume itself. That has its own thread, because the main one can be held up
 * whenever Instagram is busy, and the volume has to go back at once.
 */
class DialService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val volumeThread = HandlerThread("volume", Process.THREAD_PRIORITY_URGENT_AUDIO)
    private lateinit var volumeHandler: Handler
    private lateinit var audio: AudioManager
    /** Null when turning is left alone, to change the volume as normal. */
    private var dial: VolumeDial? = null
    private var session: MediaSession? = null
    private var silence: AudioTrack? = null
    private var otherPlayers = 0
    private var lastPressAt = 0L
    private var lastPress = ""

    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_NOT_STICKY

    override fun onCreate() {
        super.onCreate()
        running = true
        audio = getSystemService(AudioManager::class.java)
        showNotification()
        if (!wanted) stopSelf()      // left Instagram again before this had started
        startSession()
        startSilence()
        audio.registerAudioPlaybackCallback(playback, main)
        volumeThread.start()
        volumeHandler = Handler(volumeThread.looper)

        if (App.usesTurn(this)) volumeHandler.post(::startTurning) else App.log("dial taken over, presses only")
    }

    override fun onDestroy() {
        running = false
        main.removeCallbacksAndMessages(null)
        audio.unregisterAudioPlaybackCallback(playback)
        session?.release()
        silence?.release()
        volumeHandler.removeCallbacksAndMessages(null)
        volumeHandler.post {
            dial?.let { if (volume() != it.userVolume) setVolume(it.userVolume) }
            App.log("dial given back")
        }
        volumeThread.quitSafely()
        super.onDestroy()
    }

    // ---- turning (all on the volume thread)

    private fun startTurning() {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val dial = VolumeDial(max).also { dial = it }
        dial.start(volume(), now())
        if (dial.putBack) setVolume(dial.anchor)
        checkVolume.run()
        App.log("dial taken over, volume ${dial.userVolume} of $max, anchor ${dial.anchor}, Android ${Build.VERSION.SDK_INT}")
    }

    /** The volume won't stay put, so leave turning to do what it normally does. */
    private fun stopTurning(userVolume: Int) {
        App.log("volume won't stay at $userVolume (now ${volume()}): turning switched off")
        dial = null
        App.setUsesTurn(this, false)
        // The buds may listen once the dial is still.
        for (wait in longArrayOf(600, 1500)) volumeHandler.postDelayed({ if (volume() != userVolume) setVolume(userVolume) }, wait)
        main.post {
            App.service?.say("Turning now only changes the volume. Double or triple press to scroll comments.")
        }
    }

    private val checkVolume = object : Runnable {
        override fun run() {
            val dial = dial ?: return
            volumeHandler.postDelayed(this, CHECK_MS)
            val v = volume()
            val click = dial.onVolume(v, now(), App.service?.phoneVolumeKeyUsed() == true)
            if (dial.refused) return stopTurning(dial.userVolume)
            if (dial.putBack) setVolume(dial.anchor)
            if (click != 0) {
                App.log("turn $click (volume $v)")
                val at = now()
                main.post { App.service?.onTurn(click, at) }
            }
        }
    }

    private fun volume() = audio.getStreamVolume(AudioManager.STREAM_MUSIC)

    private fun setVolume(v: Int) {
        runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0) }
            .onFailure { App.log("couldn't set volume: ${it.message}") }
        val after = volume()
        if (after != v) App.log("phone ignored volume $v, still $after")
    }

    // ---- pressing

    private fun startSession() {
        session = MediaSession(this, "ReelDial").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(intent: Intent): Boolean {
                    @Suppress("DEPRECATION")
                    val event = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
                    val press = when (event.keyCode) {
                        KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
                        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> SINGLE
                        KeyEvent.KEYCODE_MEDIA_NEXT -> DOUBLE
                        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> TRIPLE
                        else -> return false
                    }
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) onPress(press)
                    return true
                }

                // Some phones send the buds' presses this way instead.
                override fun onPlay() = onPress(SINGLE)
                override fun onPause() = onPress(SINGLE)
                override fun onSkipToNext() = onPress(DOUBLE)
                override fun onSkipToPrevious() = onPress(TRIPLE)
            }, main)
            setPlaybackState(
                PlaybackState.Builder()
                    .setActions(
                        PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                            PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS,
                    )
                    .setState(PlaybackState.STATE_PLAYING, 0, 1f)
                    .build(),
            )
            isActive = true
        }
    }

    private fun onPress(press: String) {
        // The same press can arrive both ways; count it once.
        if (press == lastPress && now() - lastPressAt < 120) return
        lastPress = press
        lastPressAt = now()
        App.log("press $press")
        when (press) {
            SINGLE -> App.service?.onPress()
            DOUBLE -> App.service?.onDoublePress()
            TRIPLE -> App.service?.onTriplePress()
        }
    }

    private fun startSilence() {
        val rate = 44100
        silence = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(rate * 2)
            .build().apply {
                write(ShortArray(rate), 0, rate)
                setLoopPoints(0, rate, -1)
                play()
            }
    }

    /** When another player starts, it may take over the media buttons: take them back. */
    private val playback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
            val others = configs.size - 1
            if (others > otherPlayers) {
                main.removeCallbacks(reclaim)
                main.postDelayed(reclaim, 300)
            }
            otherPlayers = others
        }
    }

    private val reclaim = Runnable {
        silence?.run { pause(); reloadStaticData(); setLoopPoints(0, 44100, -1); play() }
        session?.isActive = true
    }

    // ---- notification (Android requires one while this runs)

    private fun showNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("dial", "Dial in use", NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(this, "dial")
            .setSmallIcon(R.drawable.ic_dial)
            .setContentTitle("The dial is controlling Reels")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(1, notification)
        }
    }

    private fun now() = SystemClock.uptimeMillis()

    companion object {
        private const val CHECK_MS = 30L
        private const val SINGLE = "single"
        private const val DOUBLE = "double"
        private const val TRIPLE = "triple"

        private var wanted = false
        private var running = false

        fun start(c: Context) {
            wanted = true
            runCatching { c.startForegroundService(Intent(c, DialService::class.java)) }
                .onFailure { App.log("Android refused to start the dial service: ${it.message}") }
        }

        fun stop(c: Context) {
            wanted = false
            // Stopping it before it has shown its notification would crash the app.
            if (running) c.stopService(Intent(c, DialService::class.java))
        }
    }
}
