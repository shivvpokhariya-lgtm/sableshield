package com.sableshield.app

import android.content.Context
import android.content.Intent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Call-start diagnostics: one timestamped log line per step of the
 * auto-start chain, kept in private prefs (survives the call ending and
 * the service stopping) AND broadcast as ACTION_STATUS so the app shows
 * it live while open.
 *
 * Every line is prefixed "DIAG:" so the UI can tell a diagnostic step
 * from a user-facing status line. On a real phone, a failed auto-start
 * is pinpointed in one run: open the app after the call, read the
 * checklist's diagnostics box, and the last lines say exactly which
 * step never fired (receiver / trampoline / service / mic / model).
 *
 * Nothing here touches audio or transcripts — step names and gate
 * results only.
 */
object CallDiagnostics {

    private const val KEY_LOG = "diag_log"
    private const val MAX_LINES = 120

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    /** Append [event] to the persistent log and broadcast it as a status. */
    fun log(context: Context, event: String) {
        val line = "${timeFormat.format(Date())} $event"
        try {
            val prefs = context.getSharedPreferences("sableshield", Context.MODE_PRIVATE)
            val lines = prefs.getString(KEY_LOG, "")
                ?.lines().orEmpty()
                .filter { it.isNotBlank() }
                .toMutableList()
            lines.add(line)
            while (lines.size > MAX_LINES) lines.removeAt(0)
            prefs.edit().putString(KEY_LOG, lines.joinToString("\n")).apply()
        } catch (ignored: Exception) {
        }
        try {
            val i = Intent(MicListenService.ACTION_STATUS)
                .putExtra(MicListenService.EXTRA_TEXT, "DIAG:$event")
            i.setPackage(context.packageName)
            context.sendBroadcast(i)
        } catch (ignored: Exception) {
        }
    }

    /** The whole persistent log, newest last. Empty when nothing ran yet. */
    fun read(context: Context): String = try {
        context.getSharedPreferences("sableshield", Context.MODE_PRIVATE)
            .getString(KEY_LOG, "") ?: ""
    } catch (e: Exception) {
        ""
    }

    fun clear(context: Context) {
        try {
            context.getSharedPreferences("sableshield", Context.MODE_PRIVATE)
                .edit().remove(KEY_LOG).apply()
        } catch (ignored: Exception) {
        }
    }
}
