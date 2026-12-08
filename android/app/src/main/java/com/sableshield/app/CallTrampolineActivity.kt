package com.sableshield.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.core.content.ContextCompat

/**
 * Invisible trampoline for automatic call listening.
 *
 * Android 12+ blocks starting a foreground service from a background
 * broadcast receiver — but a foreground activity may start one. More
 * importantly, on Android 14+ a microphone foreground service that is
 * CREATED while the app is in the background gets no mic access at all,
 * even under the battery/overlay start exemptions — only a service
 * created from a visible activity gets the mic. This translucent
 * activity is that visible activity: the receiver (or the full-screen
 * intent) opens it, it starts the mic service from the foreground and
 * finishes at once — the call screen never changes, and listening
 * starts automatically, in English + Hindi + Hinglish when Auto is
 * selected.
 *
 * Every outcome is written to CallDiagnostics. The old code swallowed
 * the start failure silently (empty catch), which made a failed
 * auto-start indistinguishable from "the receiver never fired".
 * If anything about the direct start fails, it falls back to opening
 * the main app instead.
 */
class CallTrampolineActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val lang = intent?.getStringExtra(MicListenService.EXTRA_LANG)
            ?: ModelDownloader.LANG_AUTO
        CallDiagnostics.log(this, "TRAMPOLINE opened (lang=$lang)")
        try {
            ContextCompat.startForegroundService(
                this, MicListenService.startIntent(this, lang)
            )
            CallDiagnostics.log(this, "TRAMPOLINE service start requested")
        } catch (e: Exception) {
            CallDiagnostics.log(
                this,
                "TRAMPOLINE service start FAILED: ${e.javaClass.simpleName}: ${e.message} — opening app instead"
            )
            val open = Intent(this, MainActivity::class.java).apply {
                action = CallStateReceiver.ACTION_START_LISTENING
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            startActivity(open)
        }
        finish()
    }
}
