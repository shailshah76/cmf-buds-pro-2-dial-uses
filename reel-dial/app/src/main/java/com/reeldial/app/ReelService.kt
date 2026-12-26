package com.reeldial.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Path
import android.graphics.Point
import android.graphics.Rect
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import java.util.concurrent.Executors

/**
 * Decides when the dial is ours (switch on + Instagram in front + buds connected + screen on)
 * and touches the screen on the dial's behalf.
 */
class ReelService : AccessibilityService(), Finger.Screen {
    private val main = Handler(Looper.getMainLooper())
    private val finger = Finger(this)
    private lateinit var audio: AudioManager
    private lateinit var power: PowerManager

    /** True while the dial controls Reels. */
    var active = false
        private set

    private var instagramInFront = false
    private var looking = false
    private var lookAgain = false
    private var lastStroke: GestureDescription.StrokeDescription? = null
    @Volatile private var barId: String? = null
    @Volatile private var volumeKeyDown = false
    @Volatile private var volumeKeyAt = -10_000L
    private var toastAt = -60_000L

    private val twist = Twist()
    /** Whether comments were open when last checked, and the names that give them away. */
    private var commentsOpen = false
    private var openingComments = false
    private var openedAt = -OPENING_MS
    private var closedAt = -CLOSING_MS
    private val signs = CommentSigns()
    @Volatile private var commentList: AccessibilityNodeInfo? = null

    override fun onServiceConnected() {
        audio = getSystemService(AudioManager::class.java)
        power = getSystemService(PowerManager::class.java)
        audio.registerAudioDeviceCallback(devices, main)
        registerReceiver(
            screen,
            IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) },
        )
        rememberScreen(false)
        App.service = this
        refresh()
    }

    override fun onDestroy() {
        if (App.service === this) {
            App.service = null
            setActive(false)
            audio.unregisterAudioDeviceCallback(devices)
            unregisterReceiver(screen)
        }
        main.removeCallbacksAndMessages(null)
        finder.shutdown()
        checker.shutdown()
        watcher.shutdown()
        super.onDestroy()
    }

    override fun onInterrupt() {}

    // ---- when to be active

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (!App.isOn(this)) return
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            // Perhaps the user opened comments by hand.
            if (active && !commentsOpen && !openingComments) lookForComments(triesLeft = 3)
        } else {
            refresh()
        }
    }

    fun refresh() {
        main.removeCallbacks(recheck)
        if (!App.isOn(this)) return setActive(false)
        if (looking) {
            lookAgain = true
            return
        }
        looking = true
        // Asking what is in front can mean waiting for that app, so not on this thread.
        watcher.execute {
            val front = runCatching { appInFront() }.getOrNull()
            main.post { onFront(front) }
        }
    }

    private fun onFront(front: String?) {
        looking = false
        if (!App.isOn(this)) return setActive(false)
        if (front != null) instagramInFront = front == App.INSTAGRAM
        else main.postDelayed(recheck, 250)       // mid-change: ask again in a moment
        setActive(instagramInFront && power.isInteractive && budsConnected())
        if (lookAgain) {
            lookAgain = false
            refresh()
        }
    }

    private val recheck = Runnable { refresh() }

    /** The app the user is in, looking past the keyboard, volume slider, notifications and so on. */
    private fun appInFront(): String? {
        val apps = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val window = apps.firstOrNull { it.isActive } ?: apps.maxByOrNull { it.layer }
        return window?.root?.packageName?.toString()
    }

    fun budsConnected() = BuildConfig.DEBUG ||
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }

    private fun setActive(now: Boolean) {
        if (now == active) return
        active = now
        if (now) {
            DialService.start(this)
            main.postDelayed(warmUp, 1500)
        } else {
            main.removeCallbacks(warmUp)
            commentsOpen = false
            openingComments = false
            commentList = null
            finger.release()
            DialService.stop(this)
        }
    }

    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = refresh()
    }

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refresh()
    }

    // ---- the phone's own volume buttons keep working normally

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            volumeKeyDown = event.action == KeyEvent.ACTION_DOWN
            volumeKeyAt = now()
        }
        return false
    }

    fun phoneVolumeKeyUsed() = now() - volumeKeyAt < if (volumeKeyDown) 10_000 else 1_000

    // ---- what the dial does

    // With comments open, turning scrolls them, and so do double and triple presses. A press closes them.

    fun onPress() = act(inComments = ::closeComments) { finger.flick(1) }

    fun onDoublePress() = act(inComments = { scrollComments(1) }) { finger.like() }

    fun onTriplePress() = act(inComments = { scrollComments(-1) }) { finger.flick(-1) }

    fun onHold() = act {
        finger.toggleHold()
        App.log(if (finger.holding) "2x on" else "2x off")
    }

    /** [at]: when the dial was turned, which may be a little while ago if Instagram was busy. */
    fun onTurn(click: Int, at: Long) = act(inComments = { scrollComments(click) }) {
        if (twist.onClick(click, at)) {
            finger.undoSeek()
            openComments()
        } else {
            finger.seek(click)
        }
    }

    /** Runs [inComments] if comments are on the screen, otherwise [inReel]. */
    private fun act(inComments: () -> Unit = {}, inReel: () -> Unit) {
        if (!active || openingComments) return
        // Nothing to check: comments have never been open, or are just sliding away.
        if (!commentsOpen && (signs.known.isEmpty() || now() - closedAt < CLOSING_MS)) return inReel()
        checker.execute {
            val showing = runCatching { signsShowing(signs.known) }.getOrNull()
            main.post {
                if (!active || openingComments) return@post
                // Without known signs, trust that they stay open until a press closes them.
                val sliding = commentsOpen && now() - openedAt < OPENING_MS
                if (showing != null && signs.known.isNotEmpty() && !sliding) {
                    if (showing != commentsOpen) App.log(if (showing) "comments are open" else "comments were closed")
                    commentsOpen = showing
                }
                if (commentsOpen) inComments() else inReel()
            }
        }
    }

    private fun signsShowing(names: List<String>): Boolean {
        val root = instagramRoot() ?: return false
        return names.any { id -> root.findAccessibilityNodeInfosByViewId(id).any { it.isVisibleToUser } }
    }

    // ---- comments

    private fun openComments() {
        App.log("twist: open comments")
        openingComments = true
        finder.execute {
            val opened = runCatching { pressCommentButton() }
                .onFailure { App.log("search failed: $it") }.getOrDefault(false)
            if (!opened) runCatching { logScreen("comment button") }
            main.post {
                openingComments = false
                if (!active) return@post
                if (opened) {
                    commentsOpen = true
                    openedAt = now()
                    lookForComments(triesLeft = 8)
                } else {
                    say("Reel Dial can't find the comment button here")
                }
            }
        }
    }

    private fun pressCommentButton(): Boolean {
        val nodes = allNodes(instagramRoot() ?: return false)
        val button = commentButton(nodes) ?: return false
        signs.onReel(visibleNames(nodes))
        return button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    /** Learns what shows that comments are open, trying again every so often while they slide in. */
    private fun lookForComments(triesLeft: Int) {
        main.postDelayed({
            finder.execute {
                val nodes = runCatching { allNodes(instagramRoot()!!) }.getOrDefault(emptyList())
                val list = findList(nodes)
                val found = signs.pick(visibleNames(nodes)).filter { runCatching { signsShowing(listOf(it)) }.getOrDefault(false) }
                main.post { onLooked(found, list, triesLeft) }
            }
        }, 300)
    }

    private fun onLooked(found: List<String>, list: AccessibilityNodeInfo?, triesLeft: Int) {
        if (!active || openingComments || now() - closedAt < CLOSING_MS) return
        if (found.isNotEmpty() && (commentsOpen || list != null)) {
            signs.known = found
            commentList = list
            commentsOpen = true
            App.log("comments open: ${found.joinToString { it.substringAfter('/') }}, list ${list?.let(::describe)}")
        } else if (triesLeft > 1) {
            lookForComments(triesLeft - 1)
        } else if (commentsOpen) {
            finder.execute { runCatching { logScreen("sign of comments") } }
        }
    }

    private fun scrollComments(click: Int) = checker.execute {
        val list = commentList?.takeIf { runCatching { it.refresh() && it.isVisibleToUser }.getOrDefault(false) }
            ?: runCatching { findList(allNodes(instagramRoot()!!)) }.getOrNull()
        commentList = list
        val actions = list?.actionList.orEmpty()
        // Pulling down at the top would close the comments instead of scrolling.
        val atTop = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD in actions &&
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD !in actions
        if (click < 0 && atTop) return@execute
        val area = list?.let { Rect().also(it::getBoundsInScreen) }
        val top = area?.top?.toFloat() ?: (height * 0.45f)
        val bottom = area?.let { minOf(it.bottom, height).toFloat() } ?: (height * 0.85f)
        main.post { if (active && commentsOpen) finger.scroll(click, top, bottom) }
    }

    private fun closeComments() {
        App.log("close comments")
        commentsOpen = false
        commentList = null
        closedAt = now()
        performGlobalAction(GLOBAL_ACTION_BACK)
    }

    private fun commentButton(nodes: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        val screen = size
        return nodes
            .filter { node ->
                val name = node.viewIdResourceName?.substringAfter('/').orEmpty()
                val area = Rect().also(node::getBoundsInScreen)
                node.isVisibleToUser && area.width() < screen.x * 0.35f && area.centerY() > screen.y * 0.3f &&
                    ("comment" in name || node.contentDescription?.contains("comment", ignoreCase = true) == true)
            }
            .maxByOrNull { if (it.viewIdResourceName?.endsWith("comment_button") == true) 1 else 0 }
            ?.let { found -> generateSequence(found) { it.parent }.take(4).firstOrNull { it.isClickable } }
    }

    /** The comments: the lowest wide list on the screen. The reels are a list too, but start at the top. */
    private fun findList(nodes: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        val screen = size
        val area = Rect()
        return nodes.filter { node ->
            node.getBoundsInScreen(area)
            node.isVisibleToUser && node.isScrollable && area.top > screen.y * 0.04f &&
                area.width() > screen.x * 0.85f && area.height() > screen.y * 0.2f
        }.maxByOrNull { it.getBoundsInScreen(area); area.top }
    }

    private fun visibleNames(nodes: List<AccessibilityNodeInfo>) =
        nodes.filter { it.isVisibleToUser }.mapNotNullTo(HashSet()) { it.viewIdResourceName }

    fun say(message: String) {
        if (now() - toastAt > 30_000) {
            toastAt = now()
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    // ---- touching the screen

    private val size: Point
        get() = Point().also {
            val manager = getSystemService(WindowManager::class.java)
            if (Build.VERSION.SDK_INT >= 30) {
                val bounds = manager.maximumWindowMetrics.bounds
                it.set(bounds.width(), bounds.height())
            } else {
                @Suppress("DEPRECATION")
                manager.defaultDisplay.getRealSize(it)
            }
        }
    override val width get() = size.x
    override val height get() = size.y
    override fun now() = SystemClock.uptimeMillis()

    override fun stroke(
        x0: Float, y0: Float, x1: Float, y1: Float, ms: Long, first: Boolean, last: Boolean,
    ): Boolean {
        val path = Path().apply {
            moveTo(x0, y0)
            if (x1 != x0 || y1 != y0) lineTo(x1, y1)
        }
        val previous = lastStroke
        val stroke = if (first || previous == null) GestureDescription.StrokeDescription(path, 0, ms, !last)
        else previous.continueStroke(path, 0, ms, !last)
        lastStroke = if (last) null else stroke
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), strokeResult, main)
    }

    override fun doubleTap(x: Float, y: Float): Boolean {
        val point = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(point, 0, TAP_MS))
            .addStroke(GestureDescription.StrokeDescription(point, TAP_MS + TAP_GAP_MS, TAP_MS))
            .build()
        return dispatchGesture(gesture, strokeResult, main)
    }

    private val strokeResult = object : GestureResultCallback() {
        override fun onCompleted(gesture: GestureDescription) = finger.onStrokeDone()
        override fun onCancelled(gesture: GestureDescription) {
            App.log("gesture interrupted")
            lastStroke = null
            finger.onStrokeCancelled()
        }
    }

    // ---- finding the reel's progress bar, on its own thread because a busy screen takes a while

    private val finder = Executors.newSingleThreadExecutor()
    /** Quick checks, so they never wait for a long search. */
    private val checker = Executors.newSingleThreadExecutor()
    private val watcher = Executors.newSingleThreadExecutor()

    override fun findProgressBar(answer: (Finger.Bar?) -> Unit) = finder.execute {
        val bar = runCatching { progressBar() }.onFailure { App.log("search failed: $it") }.getOrNull()
        if (bar == null) runCatching { logScreen("progress bar") }
        main.post {
            if (bar == null) say("Reel Dial can't find this reel's progress bar")
            answer(bar)
        }
    }

    /** Learn the bar's name ahead of time, so the first turn is as quick as the rest. */
    private val warmUp = Runnable { finder.execute { runCatching { progressBar() } } }

    private fun progressBar(): Finger.Bar? {
        val root = instagramRoot() ?: return null
        // Once we know its name, Instagram can hand it over directly, which is much faster.
        val node = barId?.let { id -> root.findAccessibilityNodeInfosByViewId(id).firstOrNull(::looksLikeBar) }
            ?: allNodes(root).filter(::looksLikeBar).maxByOrNull { if (it.rangeInfo != null) 1 else 0 }
            ?: return null
        barId = node.viewIdResourceName
        val area = Rect().also(node::getBoundsInScreen)
        val range = node.rangeInfo
        val fraction = if (range != null && range.max > range.min) {
            (range.current - range.min) / (range.max - range.min)
        } else {
            0.5f
        }
        App.log("bar ${describe(node)}")
        val edge = area.width() * 0.03f      // clear of the screen edges, where Android sees a back swipe
        return Finger.Bar(area.left + edge, area.right - edge, area.exactCenterY(), fraction)
    }

    private fun looksLikeBar(node: AccessibilityNodeInfo): Boolean {
        if (!node.isVisibleToUser) return false
        val named = BAR_NAMES.any { node.viewIdResourceName?.substringAfter('/')?.contains(it) == true }
        val isBar = node.rangeInfo != null || node.className?.endsWith("SeekBar") == true || named
        return isBar && isWide(node)
    }

    private fun isWide(node: AccessibilityNodeInfo): Boolean {
        val area = Rect().also(node::getBoundsInScreen)
        val screen = size
        return area.width() > screen.x * 0.5f && area.height() < screen.y * 0.12f &&
            area.centerX() in 0..screen.x && area.centerY() in screen.y / 2..screen.y
    }

    private fun instagramRoot(): AccessibilityNodeInfo? {
        forgetOldScreen()
        return windows
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .mapNotNull { it.root }
            .firstOrNull { it.packageName?.toString() == App.INSTAGRAM }
    }

    /**
     * Android remembers what was on screen. It doesn't notice everything that changes, and it holds
     * up the main thread to ask Instagram about it, so only remember things during a search.
     */
    private fun rememberScreen(on: Boolean) {
        if (Build.VERSION.SDK_INT >= 33) setCacheEnabled(on)
    }

    private fun forgetOldScreen() {
        if (Build.VERSION.SDK_INT < 33) serviceInfo = serviceInfo        // setting this clears it
    }

    private fun allNodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val found = arrayListOf(root)
        var i = 0
        rememberScreen(true)
        try {
            while (i < found.size && found.size < 2000) {
                val node = found[i++]
                for (c in 0 until node.childCount) node.getChild(c)?.let(found::add)
            }
        } finally {
            rememberScreen(false)
        }
        return found
    }

    /** For "Copy report": the names and shapes of things on screen. Never their text. */
    private fun logScreen(missing: String) {
        val root = instagramRoot() ?: return App.log("no Instagram window")
        val shown = allNodes(root).filter { it.isVisibleToUser && (it.viewIdResourceName != null || isWide(it)) }
        App.log("no $missing among ${shown.size} items")
        shown.takeLast(60).forEach { App.log("  ${describe(it)}") }
    }

    private fun describe(node: AccessibilityNodeInfo): String {
        val area = Rect().also(node::getBoundsInScreen)
        val range = node.rangeInfo?.let { "${it.min}..${it.current}..${it.max}" }
        return "${node.className} ${node.viewIdResourceName} ${area.toShortString()} range=$range"
    }

    private companion object {
        const val TAP_MS = 45L
        /** While comments slide in or out, what is on the screen says little. */
        const val OPENING_MS = 2500L
        const val CLOSING_MS = 700L
        const val TAP_GAP_MS = 85L
        val BAR_NAMES = listOf("scrub", "seek", "progress")
    }
}
