package com.reeldial.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper

/**
 * Never seen. Android starts this when the dial is held. If Reel Dial is in use it toggles 2x,
 * otherwise it passes the hold on to the normal voice assistant.
 */
class HoldActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val service = App.service
        if (service?.active == true) {
            App.log("hold")
            // Give Instagram a moment to be in front again before touching it.
            Handler(Looper.getMainLooper()).postDelayed({ service.onHold() }, 200)
        } else {
            openAssistant()
        }
        finish()
    }

    private fun openAssistant() {
        val others = packageManager.queryIntentActivities(Intent(Intent.ACTION_VOICE_COMMAND), 0)
            .map { it.activityInfo }
            .filter { it.packageName != packageName && it.exported }
        val assistant = others.firstOrNull { it.packageName == GOOGLE } ?: others.firstOrNull() ?: return
        runCatching {
            startActivity(
                Intent(Intent.ACTION_VOICE_COMMAND)
                    .setClassName(assistant.packageName, assistant.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure { App.log("couldn't open the assistant: ${it.message}") }
    }

    private companion object {
        const val GOOGLE = "com.google.android.googlequicksearchbox"
    }
}
