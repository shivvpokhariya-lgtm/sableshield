package com.sableshield.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat

/**
 * Call-state detection only. PHONE_STATE carries OFFHOOK / IDLE / RINGING
 * — never audio.
 *
 * Auto-start chain (Android 14/15, targetSdk 35), in order:
 *
 *  RINGING — warm-up. The service is started now (same path as OFFHOOK)
 *  so the voice models load while the phone is still ringing and the mic
 *  is already live by the time the call is answered. Only the direct
 *  trampoline start is attempted here: posting a full-screen intent while
 *  the incoming-call screen is up could yank focus away from Answer, so
 *  the full-screen intent is reserved for OFFHOOK.
 *
 *  OFFHOOK — a call is now active. If the service is not already running
 *  (outgoing call, or the RINGING attempt failed), the same start is
 *  attempted again, this time with the full-screen intent as well.
 *
 *  How the service gets started (mic access matters — see below):
 *   1. Direct trampoline activity start, when the overlay permission is
 *      on. Works on Android 14 and below. On Android 15 the
 *      background-activity ban ALSO needs a currently visible overlay,
 *      which the app cannot have before a call starts, so this attempt
 *      is silently dropped by the system on 15 — it is tried anyway
 *      (harmless) and the failure is logged, not swallowed.
 *   2. Full-screen-intent notification, when the user granted the
 *      full-screen-intent switch (Android 14+, OFF by default for
 *      sideloaded APKs — the in-app checklist deep-links to it). This is
 *      the real automatic path on Android 15: the intent opens the
 *      trampoline in the foreground. The trampoline then starts the mic
 *      service from the foreground and finishes at once — the call
 *      screen never changes.
 *   3. High-priority tap-to-start notification, when neither of the
 *      above is available (or the full-screen intent is not granted).
 *      One tap opens the app, which starts listening from the
 *      foreground. Needs POST_NOTIFICATIONS — if that is denied the
 *      notification is invisible, and the diagnostic log says so.
 *
 *  Why the trampoline exists at all: on Android 14+, a foreground
 *  service of type microphone that is CREATED while the app is in the
 *  background gets NO mic access ("Foreground service started from
 *  background can not have location/camera/microphone access"), even
 *  under the battery-optimisation / overlay start exemptions. Only a
 *  service created while the app has a visible activity — the
 *  trampoline, or the app opened from a notification tap — gets the
 *  mic. So the receiver deliberately does NOT call startForegroundService
 *  itself; every path goes through a foreground activity.
 *
 *  IDLE — the service stops itself and the call notifications are
 *  cancelled. Nothing is ever recorded or stored — transcripts live
 *  only in memory for the duration of the call.
 *
 *  Model gate: a missing voice model NO LONGER blocks the auto path.
 *  The service starts anyway, installs the model mid-call (bundled
 *  asset first, then network download) and starts listening the moment
 *  a model is ready — instead of the old behaviour where a missing
 *  model silently meant "no auto-start, ever". (Root cause, fixed
 *  2026-12-08: ModelDownloader required graph/HCLG.fst, which neither
 *  small model ships, so no model could ever count as downloaded.)
 *
 *  Every step is written to CallDiagnostics, so a failed auto-start on
 *  a real phone is pinpointed in one run from the app's diagnostics box.
 */
class CallStateReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_START_LISTENING = "com.sableshield.app.START_LISTENING"
        const val CHANNEL_CALL = "sableshield_call"
        const val NOTIF_CALL_ID = 2001
        const val NOTIF_FSI_ID = 2003
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        when (state) {
            // Save the incoming number for the in-app Report flow.
            // (Needs READ_CALL_LOG on newer Android to be delivered.)
            TelephonyManager.EXTRA_STATE_RINGING -> {
                val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
                if (!number.isNullOrEmpty()) {
                    context.getSharedPreferences("sableshield", Context.MODE_PRIVATE)
                        .edit().putString("last_caller", number).apply()
                }
                CallDiagnostics.log(context, "RECEIVER_RINGING number=${number != null}")
                // Warm-up: start listening now so the models are loaded
                // and the mic is live by OFFHOOK. Full-screen intent is
                // deliberately NOT posted while ringing (see class doc).
                attemptAutoStart(context, postFullScreen = false)
            }
            TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                CallDiagnostics.log(context, "RECEIVER_OFFHOOK")
                // Outgoing call (no RINGING first), or the RINGING
                // attempt failed: try again, this time with the
                // full-screen intent as well.
                attemptAutoStart(context, postFullScreen = true)
            }
            TelephonyManager.EXTRA_STATE_IDLE -> {
                CallDiagnostics.log(context, "RECEIVER_IDLE call ended")
                context.stopService(Intent(context, MicListenService::class.java))
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.cancel(NOTIF_CALL_ID)
                nm.cancel(NOTIF_FSI_ID)
            }
        }
    }

    /**
     * One attempt at the automatic path. Returns normally in all cases —
     * every outcome (including "nothing was possible") is logged.
     */
    private fun attemptAutoStart(context: Context, postFullScreen: Boolean) {
        if (MicListenService.isRunning) {
            CallDiagnostics.log(context, "AUTO_START skipped — service already running")
            return
        }
        val prefs = context.getSharedPreferences("sableshield", Context.MODE_PRIVATE)
        val lang = prefs.getString("lang", ModelDownloader.LANG_AUTO)
            ?: ModelDownloader.LANG_AUTO
        val gates = CallStartGates.evaluate(context)
        CallDiagnostics.log(context, CallStartGates.describe(gates))

        if (!gates.mic) {
            // Mic is the one hard gate: without it the service cannot
            // listen at all, so the tap notification (which opens the
            // app to grant it) is the only honest path.
            CallDiagnostics.log(context, "AUTO_START blocked — mic permission missing")
            postTapNotification(context, gates)
            return
        }
        if (!gates.modelReady) {
            // NOT a blocker any more: the service installs the model
            // mid-call. Logged so the diagnostics show why listening
            // may start a few seconds late.
            CallDiagnostics.log(
                context,
                "AUTO_START model missing (${gates.modelMissing.joinToString(",")}) — service will install it mid-call"
            )
        }

        var autoPathTried = false
        if (gates.overlay) {
            autoPathTried = true
            try {
                context.startActivity(trampolineIntent(context, lang))
                CallDiagnostics.log(context, "TRAMPOLINE_LAUNCHED direct start (overlay on)")
            } catch (e: Exception) {
                // Android 15 drops this silently when no overlay is
                // currently visible; any other failure lands here too.
                CallDiagnostics.log(context, "TRAMPOLINE direct start failed: ${e.javaClass.simpleName}: ${e.message}")
            }
        } else {
            CallDiagnostics.log(context, "TRAMPOLINE direct start skipped — overlay off")
        }

        if (postFullScreen && gates.fullScreenIntent) {
            autoPathTried = true
            postFullScreenNotification(context, trampolineIntent(context, lang))
            CallDiagnostics.log(context, "FSI_NOTIFICATION posted")
        } else if (postFullScreen) {
            CallDiagnostics.log(
                context,
                "FSI_NOTIFICATION skipped — full-screen-intent switch off (Android 14+ sideloaded default). Enable it from the app checklist for auto-start on Android 15."
            )
        }

        if (!autoPathTried) {
            // No automatic path exists on this phone right now.
            CallDiagnostics.log(context, "AUTO_START unavailable — overlay off and full-screen intent off")
            postTapNotification(context, gates)
        } else if (!gates.fullScreenIntent && Build.VERSION.SDK_INT >= 35) {
            // Android 15: the direct start was most likely dropped (no
            // visible overlay), and there is no FSI to carry it. Leave
            // the user a tap fallback as well — it costs one
            // notification and saves the call.
            postTapNotification(context, gates)
            CallDiagnostics.log(context, "TAP_NOTIFICATION posted as Android 15 fallback (no FSI)")
        }
    }

    private fun trampolineIntent(context: Context, lang: String): Intent =
        Intent(context, CallTrampolineActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
            putExtra(MicListenService.EXTRA_LANG, lang)
        }

    private fun postTapNotification(context: Context, gates: CallStartGates.Status) {
        if (!gates.notifications) {
            // The notification would be posted into the void. Say so in
            // the diagnostics instead of pretending the user was told.
            CallDiagnostics.log(
                context,
                "TAP_NOTIFICATION NOT VISIBLE — POST_NOTIFICATIONS denied. Grant notifications from the app checklist."
            )
        }
        val open = Intent(context, MainActivity::class.java).apply {
            action = ACTION_START_LISTENING
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            context, 0, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_CALL,
                context.getString(R.string.notif_channel),
                NotificationManager.IMPORTANCE_HIGH
            )
            nm.createNotificationChannel(ch)
        }
        val text = when {
            !gates.mic -> "Mic permission is off — tap to open the app and grant it, then listening starts."
            !gates.modelReady -> "Voice model not set up yet — tap to open the app, it installs itself and starts listening."
            else -> context.getString(R.string.notif_call_text)
        }
        val notif = NotificationCompat.Builder(context, CHANNEL_CALL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(context.getString(R.string.notif_call_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIF_CALL_ID, notif)
        CallDiagnostics.log(context, "TAP_NOTIFICATION posted (mic=${gates.mic} model=${gates.modelReady})")
    }

    private fun postFullScreenNotification(context: Context, tramp: Intent) {
        val pending = PendingIntent.getActivity(
            context, 1, tramp,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_CALL,
                context.getString(R.string.notif_channel),
                NotificationManager.IMPORTANCE_HIGH
            )
            nm.createNotificationChannel(ch)
        }
        val notif = NotificationCompat.Builder(context, CHANNEL_CALL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(context.getString(R.string.notif_call_title))
            .setContentText(context.getString(R.string.notif_fsi_text))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setFullScreenIntent(pending, true)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIF_FSI_ID, notif)
    }
}
