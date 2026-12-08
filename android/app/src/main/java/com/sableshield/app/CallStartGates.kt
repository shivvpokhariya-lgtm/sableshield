package com.sableshield.app

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * The auto-start gates, in ONE place — the receiver, the service and the
 * in-app checklist all read the same evaluation, so they can never
 * disagree about what is missing.
 *
 * Why each gate exists (Android 14/15, targetSdk 35):
 *
 *  - Mic: RECORD_AUDIO. Without it the mic service cannot start at all.
 *  - Phone state: READ_PHONE_STATE. Without it the PHONE_STATE broadcast
 *    never reaches the receiver, so no call is ever seen.
 *  - Notifications: POST_NOTIFICATIONS (Android 13+). Without it the
 *    tap-to-start / full-screen fallback notifications are posted into
 *    the void — the user sees nothing at all.
 *  - Overlay: SYSTEM_ALERT_WINDOW. On Android 14 it is the exemption
 *    that lets the receiver launch the trampoline activity from the
 *    background; it also draws the verdict banner over the call screen.
 *    On Android 15 the exemption ALSO needs a currently visible overlay,
 *    which the app cannot have before a call starts — so overlay alone
 *    is NOT enough on 15 (see full-screen intent).
 *  - Full-screen intent: USE_FULL_SCREEN_INTENT + the user-granted
 *    "Manage full screen intents" switch (Android 14+,
 *    NotificationManager.canUseFullScreenIntent()). This is the real
 *    automatic path on Android 15: the full-screen intent opens the
 *    trampoline in the foreground, which is also what gives the mic
 *    service its while-in-use mic access (Android 14+ blocks mic access
 *    for a foreground service created from the background, even under
 *    the battery/overlay start exemptions). Sideloaded APKs have this
 *    switch OFF by default — it must be turned on by hand, which is why
 *    the checklist deep-links straight to it.
 *  - Battery optimisation ignored: turning it off is a foreground-service
 *    background-start exemption and stops the system/OEM power manager
 *    deferring the receiver. It does NOT by itself grant mic access on
 *    Android 14+ — the trampoline/FSI foreground activity is still
 *    needed for that — but without it the receiver may never run on
 *    aggressive OEM skins.
 *  - Voice model: at least one model for the selected language must pass
 *    ModelDownloader.isDownloaded(). (Fixed 2026-12-08: the old check
 *    required graph/HCLG.fst, which neither small model ships, so it
 *    could never pass.) A missing model no longer blocks the auto path —
 *    the service installs it mid-call — but the checklist still shows it
 *    so the user can fix it before a call.
 *
 * Sideloaded-APK trap: on Android 13+, installing from an APK (not the
 * Play Store) puts the app under "restricted settings" — the overlay
 * (and notification) switches are greyed out until the user opens App
 * info → ⋮ → "Allow restricted settings". The checklist shows that hint
 * next to the overlay row when the overlay is missing.
 */
object CallStartGates {

    data class Status(
        val mic: Boolean,
        val phoneState: Boolean,
        val notifications: Boolean,
        val overlay: Boolean,
        val fullScreenIntent: Boolean,
        val batteryOptimizedIgnored: Boolean,
        val modelReady: Boolean,
        val modelMissing: List<String>
    ) {
        /** The automatic path can fire: mic + a way to open the trampoline. */
        val autoStartPossible: Boolean get() = mic && (overlay || fullScreenIntent)
        /** Everything the checklist wants, for a fully automatic call. */
        val allReady: Boolean get() = mic && phoneState && notifications &&
            overlay && fullScreenIntent && batteryOptimizedIgnored && modelReady
    }

    fun evaluate(context: Context): Status {
        val mic = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val phoneState = ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        val notifications = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val overlay = Settings.canDrawOverlays(context)
        val fullScreenIntent = if (Build.VERSION.SDK_INT >= 34) {
            try {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE)
                    as NotificationManager
                nm.canUseFullScreenIntent()
            } catch (e: Exception) {
                false
            }
        } else {
            // Below Android 14 the full-screen-intent permission is
            // granted at install time — nothing for the user to enable.
            true
        }
        val batteryIgnored = try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(context.packageName)
        } catch (e: Exception) {
            false
        }
        val prefs = context.getSharedPreferences("sableshield", Context.MODE_PRIVATE)
        val lang = prefs.getString("lang", ModelDownloader.LANG_AUTO)
            ?: ModelDownloader.LANG_AUTO
        val wanted = when (lang) {
            ModelDownloader.LANG_HI -> listOf(ModelDownloader.LANG_HI)
            ModelDownloader.LANG_EN -> listOf(ModelDownloader.LANG_EN)
            else -> listOf(ModelDownloader.LANG_EN, ModelDownloader.LANG_HI)
        }
        val missing = wanted.filter { !ModelDownloader.isDownloaded(context, it) }
        return Status(
            mic = mic,
            phoneState = phoneState,
            notifications = notifications,
            overlay = overlay,
            fullScreenIntent = fullScreenIntent,
            batteryOptimizedIgnored = batteryIgnored,
            modelReady = missing.isEmpty(),
            modelMissing = missing
        )
    }

    /** One-line gate summary for the diagnostic log. */
    fun describe(status: Status): String =
        "GATES mic=${b(status.mic)} phone=${b(status.phoneState)} " +
            "notif=${b(status.notifications)} overlay=${b(status.overlay)} " +
            "fsi=${b(status.fullScreenIntent)} battery=${b(status.batteryOptimizedIgnored)} " +
            "model=${b(status.modelReady)}" +
            if (status.modelMissing.isNotEmpty()) " missing=${status.modelMissing.joinToString(",")}" else ""

    private fun b(v: Boolean): String = if (v) "1" else "0"

    // ---------- deep links to the exact settings page for each gate ----------

    fun overlaySettingsIntent(context: Context): Intent = Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}")
    )

    /** Android 14+ only; below 14 the switch does not exist. */
    fun fullScreenIntentSettingsIntent(context: Context): Intent = Intent(
        Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
        Uri.parse("package:${context.packageName}")
    )

    fun batterySettingsIntent(context: Context): Intent = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:${context.packageName}")
    )

    fun notificationSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }

    /** App info — where "Allow restricted settings" lives for sideloaded apps. */
    fun appInfoIntent(context: Context): Intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.parse("package:${context.packageName}")
    )
}
