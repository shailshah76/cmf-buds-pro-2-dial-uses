package com.reeldial.app

import android.app.Activity
import android.app.StatusBarManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/** The one screen: the switch, what's left to set up, and what the dial does. */
class MainActivity : Activity() {
    private lateinit var page: LinearLayout
    private lateinit var onSwitch: Switch
    private lateinit var holdSwitch: Switch
    private lateinit var turnSwitch: Switch
    private lateinit var turnNote: TextView
    private lateinit var status: TextView
    private lateinit var accessibility: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(page); clipToPadding = false }
        fitSystemBars(scroll)

        text(getString(R.string.app_name), 30f, bold = true)
        onSwitch = switch("Use the dial for Reels", 20f) { App.setOn(this, it); show() }
        status = text("", 15f)
        accessibility = button("Allow accessibility access") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        heading("What the dial does in Instagram")
        text("Press: next reel\nDouble press: like\nTriple press: previous reel\n" +
            "Turn: back or ahead in the reel\nHold: 2x on, again for off\n" +
            "Quick twist there and back: open comments")
        text("With comments open:\nDouble press or turn: scroll down\nTriple press or turn back: scroll up\n" +
            "Press: close")
        turnSwitch = switch("Use turning", 16f) { App.setUsesTurn(this, it); show() }
        turnNote = text("", 13f)
        holdSwitch = switch("Use press and hold for 2x", 16f) { use ->
            App.setUsesHold(this, use)
            if (use) toast("Hold the dial once, pick Reel Dial, then Always")
        }

        heading("Set these in Nothing X first")
        text("Controls, then Dial:\nSingle press: Play / Pause\nDouble press: Skip forward\n" +
            "Triple press: Skip back\nPress and hold: Voice assistant\nTurn: Volume")

        heading("Extras")
        if (Build.VERSION.SDK_INT >= 33) button("Add the on/off button to Quick Settings") { addTile() }
        button("Copy report") { copyReport() }
        text("If something doesn't work, try it once, then copy the report. It holds dial and screen " +
            "layout details, no text from your screen.", 13f)
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        show()
    }

    private fun show() {
        onSwitch.isChecked = App.isOn(this)
        holdSwitch.isChecked = App.usesHold(this)
        val turn = App.usesTurn(this)
        turnSwitch.isChecked = turn
        turnNote.text = if (turn) {
            "The volume moves for a moment with each turn. If it won't go back, this switches itself off."
        } else {
            "Off: turning only changes the volume. It switches itself off if the volume won't go back " +
                "after a turn. To open comments, tap them on the screen."
        }
        val service = App.service
        accessibility.visibility = if (service == null) View.VISIBLE else View.GONE
        status.text = when {
            service == null -> "One thing left: allow accessibility access, so it can swipe for you."
            !App.isOn(this) -> "Off. The dial works as normal."
            !service.budsConnected() -> "On, waiting for your buds to connect."
            else -> "On. Open Instagram and use the dial. Everywhere else it works as normal."
        }
    }

    private fun copyReport() {
        val report = "Reel Dial ${BuildConfig.VERSION_NAME}, ${Build.MANUFACTURER} ${Build.MODEL}, " +
            "Android ${Build.VERSION.RELEASE}, on=${App.isOn(this)}, hold=${App.usesHold(this)}, turn=${App.usesTurn(this)}\n${App.logText()}"
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Reel Dial", report))
        toast("Report copied")
    }

    private fun addTile() {
        if (Build.VERSION.SDK_INT < 33) return
        getSystemService(StatusBarManager::class.java).requestAddTileService(
            ComponentName(this, ToggleTile::class.java), getString(R.string.app_name),
            Icon.createWithResource(this, R.drawable.ic_dial), mainExecutor,
        ) {}
    }

    // ---- small helpers for building the screen

    private fun heading(s: String) = text(s, 18f, bold = true).also { it.setPadding(0, dp(24), 0, 0) }

    private fun text(s: String, size: Float = 16f, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        setLineSpacing(0f, 1.25f)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        add(this)
    }

    private fun switch(s: String, size: Float, changed: (Boolean) -> Unit) = Switch(this).apply {
        text = s
        textSize = size
        minHeight = dp(56)
        // Only the user's own taps, not when show() updates it.
        setOnClickListener { changed(isChecked) }
        add(this)
    }

    private fun button(s: String, clicked: () -> Unit) = Button(this).apply {
        text = s
        isAllCaps = false
        setOnClickListener { clicked() }
        add(this)
    }

    private fun add(view: View) = page.addView(
        view,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(8) },
    )

    private fun fitSystemBars(view: View) {
        val side = dp(24)
        view.setPadding(side, side, side, side)
        view.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(side + bars.left, side + bars.top, side + bars.right, side + bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(side, side + insets.systemWindowInsetTop, side, side + insets.systemWindowInsetBottom)
            }
            insets
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
}
