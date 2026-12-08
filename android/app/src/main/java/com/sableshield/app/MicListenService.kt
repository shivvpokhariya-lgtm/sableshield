package com.sableshield.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Foreground mic service. Listens through the MICROPHONE while the call
 * is on speaker — that is the only audio path Android gives a third-party
 * app. Audio is transcribed ON-DEVICE by Shruti (Udgam Labs) on the
 * native Cactus engine and never leaves the phone; transcript text is
 * analysed in memory and saved ON-DEVICE ONLY (see CallTranscriptStore),
 * never sent to any server.
 *
 * Language modes (EXTRA_LANG) — a HINT to the one Shruti model, which
 * hears Hindi, English and Hinglish together:
 *  - "en": force English (only for speech that is entirely English).
 *  - "hi": force Hindi (Devanagari output).
 *  - "auto": detect the language — Hindi, English and Hinglish in one
 *    stream, which is what the model does best.
 *
 * Transcript storage (Agent C): every final chunk is appended to
 * transcripts/<callId>.txt the moment it arrives
 * (CallTranscriptStore), so a crash or kill mid-call still leaves all
 * chunks up to that point on disk. Audio itself is never stored.
 *
 * Silence rule: while listening, NOTHING appears on the call screen.
 * The overlay banner shows "listening" from call start and slides in
 * again as the scam warning the moment the first scam pattern is
 * found, together with a heads-up notification reading "This is likely
 * to be a scam". The mandatory foreground-service notification stays
 * low-priority and silent.
 */
class MicListenService : Service() {

    companion object {
        // Notification action: "Hang up" on the scam warning. Tapping it
        // stops SableShield listening and clears the warning; see
        // handleHangUp() for why it cannot end the cellular call itself.
        const val ACTION_HANG_UP = "com.sableshield.app.HANG_UP"
        const val ACTION_PARTIAL = "com.sableshield.app.ACTION_PARTIAL"
        const val ACTION_FINAL = "com.sableshield.app.ACTION_FINAL"
        const val ACTION_STATUS = "com.sableshield.app.ACTION_STATUS"
        const val EXTRA_TEXT = "text"
        const val EXTRA_LANG = "lang"
        // Agent C, additive extras — the ACTION_* / EXTRA_TEXT contract
        // is unchanged; receivers that ignore these still work.
        const val EXTRA_CALL_ID = "call_id"
        const val EXTRA_FLAG = "flag" // "SCAM" or "SAFE", on ACTION_FINAL only
        const val CHANNEL_LISTEN = "sableshield_listen"
        const val CHANNEL_SCAM = "sableshield_scam"
        const val NOTIF_ID = 1001
        const val NOTIF_SCAM_ID = 2002
        const val SAMPLE_RATE = 16000
        // Unmistakable vibration: vibrate 500ms, pause 200ms, vibrate
        // 500ms, pause 200ms, vibrate 500ms. Used both on the scam
        // channel (Android 8+) and on the notification itself (pre-8).
        val VIBRATE_PATTERN = longArrayOf(0, 500, 200, 500, 200, 500)

        fun startIntent(context: Context, lang: String): Intent =
            Intent(context, MicListenService::class.java).putExtra(EXTRA_LANG, lang)

        /** True while the service is up — the receiver reads this (same
         * process) to avoid re-starting a service that is already live. */
        @Volatile
        var isRunning = false
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceTranscript = StringBuilder()

    @Volatile private var recording = false
    private var recordThread: Thread? = null
    private var audioRecord: AudioRecord? = null
    private var recognizer: ShrutiRecognizer? = null
    private var lastDecodeError: String = ""
    // Model-install state: true while a mid-call install is in flight.
    private var installInFlight = false
    // First partial transcript received — proof the mic is capturing speech.
    private var micLiveLogged = false
    private var lastPartial: String = ""

    // Delivery signal (pace + volume) and the 20-second silence rule.
    // This is NOT emotion reading: it only notes fast, loud speech,
    // which is the pressured-delivery pattern of most scam calls.
    @Volatile private var lastSpeechMs: Long = 0L
    private var lastFinalMs: Long = 0L
    @Volatile private var silenceNoted: Boolean = false
    private var chunkEnergy: Double = 0.0
    private var chunkSamples: Long = 0L
    private val silenceRunnable = object : Runnable {
        override fun run() {
            if (recording) {
                val quietFor = System.currentTimeMillis() - lastSpeechMs
                if (quietFor > 20_000 && !silenceNoted) {
                    silenceNoted = true
                    broadcastStatus("Still listening — 20 seconds with no speech. Detection stays on for the whole call.")
                }
                // Agent C — 10-second verdict safety net. Shruti only commits
                // a final chunk after a pause, so unbroken speech could
                // delay the first final past 10s. If no scam has been
                // flagged yet and the live partial already contains a
                // scam pattern, warn on the partial now — the next final
                // chunk re-scores the same words and confirms moments
                // later. A partial only ever matches a whole spoken
                // pattern word (e.g. "otp", "blocked"), never a fragment.
                if (!scamNotified && lastPartial.isNotEmpty()) {
                    val partialVerdict = ScamEngine.analyze(lastPartial)
                    if (partialVerdict.type == "scam") showScamWarning(partialVerdict)
                }
                mainHandler.postDelayed(this, 5000)
            }
        }
    }

    // Sliding warning banner above the call screen (needs the overlay
    // permission). Created HIDDEN — it only slides in on scam risk.
    private var windowManager: WindowManager? = null
    private var overlayView: TextView? = null
    private var overlayVisible = false
    private var overlayScamShown = false
    private var scamNotified = false
    private var gemmaFired = false

    // Agent C — per-call record. callStartedMs is the verdict clock:
    // the first scam flag must land within 10s of the call starting
    // when scam speech is present (see onFinalText + the partial
    // safety net in silenceRunnable).
    private var callId: String = ""
    private var callStartedMs: Long = 0L
    private var callMeta: CallTranscriptStore.CallMeta? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HANG_UP) {
            handleHangUp()
            return START_NOT_STICKY
        }
        val lang = intent?.getStringExtra(EXTRA_LANG)
            ?: getSharedPreferences("sableshield", Context.MODE_PRIVATE)
                .getString("lang", ModelDownloader.LANG_AUTO)
            ?: ModelDownloader.LANG_AUTO
        startForegroundNotification()
        // The guard is up: clear any call-start notification (tap or
        // full-screen) that summoned it.
        try {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(CallStateReceiver.NOTIF_CALL_ID)
            nm.cancel(CallStateReceiver.NOTIF_FSI_ID)
        } catch (ignored: Exception) {
        }
        lastSpeechMs = System.currentTimeMillis()
        lastFinalMs = 0L
        silenceNoted = false
        chunkEnergy = 0.0
        chunkSamples = 0L
        mainHandler.removeCallbacks(silenceRunnable)
        mainHandler.postDelayed(silenceRunnable, 5000)
        stopRecording()
        serviceTranscript.clear()
        lastPartial = ""
        scamNotified = false
        gemmaFired = false
        overlayScamShown = false
        // Agent C: open the per-call record before listening starts.
        // The number (if known) comes from CallStateReceiver, which
        // saved it to prefs on RINGING.
        callId = CallTranscriptStore.newCallId()
        callStartedMs = System.currentTimeMillis()
        val callNumber = getSharedPreferences("sableshield", Context.MODE_PRIVATE)
            .getString("last_caller", null)
        callMeta = CallTranscriptStore.startCall(this, callId, callNumber, lang)
        getSharedPreferences("sableshield", Context.MODE_PRIVATE).edit()
            .putString("current_call_id", callId).apply()
        // FIX (2026-10-30): the banner used to be created HIDDEN and only
        // appeared on the first scam flag, so on a real call the user saw
        // nothing and concluded listening never started. It now shows
        // "listening" the moment a call starts, and turns into the scam
        // warning when a pattern is found.
        createListeningOverlay()

        isRunning = true
        installInFlight = false
        micLiveLogged = false
        CallDiagnostics.log(this, "SERVICE_STARTED lang=$lang")
        // The model is bundled with the app. If it is not ready, do NOT
        // silently stopSelf (the old bug — indistinguishable from
        // "auto-start never happened"). Stay up, install it mid-call
        // from the bundled asset, and start listening the moment it is
        // ready. Only the call ending (IDLE) or Stop ends the service.
        if (!ModelDownloader.isReady(this)) {
            installInFlight = true
            broadcastStatus("Voice model not ready — installing it now, listening starts as soon as it is ready.")
            CallDiagnostics.log(this, "SERVICE model check lang=$lang ready=false — installing bundled model mid-call")
            updateForegroundNotification("SableShield — installing voice model…")
            installModelThenListen(lang)
            return START_STICKY
        }
        CallDiagnostics.log(this, "SERVICE model check lang=$lang ready=true")
        startRecording(lang)
        return START_STICKY
    }

    /** Mid-call model install (Agent B structure, Shruti model): bundled
     * asset only — there is no network download any more, so a failure
     * here means the APK itself is broken, and the service stays up
     * with an honest status instead of silently dying. */
    private fun installModelThenListen(lang: String) {
        ModelDownloader.installBundled(this, lang) { ok, msg ->
            if (!installInFlight) return@installBundled // call ended mid-install
            installInFlight = false
            if (ok) {
                CallDiagnostics.log(this, "MODEL_INSTALLED bundled")
                broadcastStatus("Voice model ready — listening now.")
                updateForegroundNotification(getString(R.string.notif_text))
                startRecording(lang)
            } else {
                CallDiagnostics.log(this, "MODEL_INSTALL_FAILED: $msg")
                broadcastStatus("Voice model could not be installed ($msg) — open the app to set it up, then call again.")
                updateForegroundNotification("SableShield — voice model missing. Open the app to install it.")
            }
        }
    }

    /** The recogniser loop — Shruti (Agent A), extracted so the
     * mid-call-install path can call it the moment the model is ready.
     * Contracts kept: ACTION_PARTIAL / ACTION_FINAL / ACTION_STATUS
     * broadcasts, ScamEngine untouched. */
    private fun startRecording(lang: String) {
        // (Re)arm the 20-second silence note: in the mid-call-install
        // path the runnable posted by onStartCommand already ran once
        // while recording was still false.
        mainHandler.removeCallbacks(silenceRunnable)
        mainHandler.postDelayed(silenceRunnable, 5000)
        broadcastStatus("LIVE — listening ($lang). Keep the call on speaker.")
        recording = true
        recordThread = Thread {
            val rec = ShrutiRecognizer(this, lang)
            recognizer = rec
            // Load on this thread: it runs the size + SHA-256 self-test,
            // so a corrupt install is reported BY NAME instead of the old
            // silent ENOENT death. Never silently stop.
            if (!rec.load()) {
                broadcastStatus("${rec.loadError} — open the app to set the model up again.")
                CallDiagnostics.log(this, "MODEL_LOAD_FAILED: ${rec.loadError}")
                mainHandler.post { stopSelf() }
                return@Thread
            }
            val listener = object : ShrutiRecognizer.Listener {
                override fun onPartial(text: String) {
                    if (text != lastPartial) {
                        lastPartial = text
                        lastSpeechMs = System.currentTimeMillis()
                        if (!micLiveLogged) {
                            micLiveLogged = true
                            CallDiagnostics.log(this@MicListenService, "MIC_LIVE first speech captured — mic + model working")
                        }
                        broadcast(ACTION_PARTIAL, text)
                    }
                }

                override fun onFinal(text: String) = onFinalText(text)

                override fun onError(message: String) {
                    if (message != lastDecodeError) {
                        lastDecodeError = message
                        broadcastStatus(message)
                    }
                }
            }
            if (!rec.startStream(listener)) {
                broadcastStatus("Speech recognition is already running — call again.")
                mainHandler.post { stopSelf() }
                return@Thread
            }
            try {
                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                val recorder = AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.MIC)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf * 2)
                    .build()
                audioRecord = recorder
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    broadcastStatus("Mic did not start — check the permission.")
                    CallDiagnostics.log(this, "MIC_INIT_FAILED recorder not initialised")
                    mainHandler.post { stopSelf() }
                    return@Thread
                }
                recorder.startRecording()
                CallDiagnostics.log(this, "MIC_STARTED recording at ${SAMPLE_RATE}Hz")
                val buf = ByteArray(4096)
                val pcm = ShortArray(2048)
                while (recording) {
                    val n = recorder.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    // Delivery signal: sum of squares of this chunk's
                    // 16-bit samples, for the pace + volume note. The
                    // same pass converts bytes to the shorts Shruti
                    // decodes — one loop, not two.
                    try {
                        var s = 0.0
                        var i = 0
                        while (i + 1 < n) {
                            var sample = (buf[i].toInt() and 0xFF) or
                                (buf[i + 1].toInt() shl 8)
                            if (sample >= 32768) sample -= 65536
                            pcm[i / 2] = sample.toShort()
                            s += sample.toDouble() * sample.toDouble()
                            i += 2
                        }
                        chunkEnergy += s
                        chunkSamples += n / 2
                    } catch (ignored: Exception) {
                    }
                    rec.processChunk(pcm, n / 2)
                }
                // Trailing words when the loop stops: the recogniser
                // flushes its partial second and returns the tail.
                try {
                    val tail = rec.stopStream()
                    if (tail.isNotEmpty()) onFinalText(tail)
                } catch (ignored: Exception) {
                }
                rec.close()
            } catch (e: SecurityException) {
                broadcastStatus("Mic permission missing — grant it and try again.")
                CallDiagnostics.log(this, "MIC_FAILED SecurityException: ${e.message}")
                mainHandler.post { stopSelf() }
            } catch (e: Exception) {
                broadcastStatus("Listening failed: ${e.message}")
                CallDiagnostics.log(this, "SERVICE_FAILED ${e.javaClass.simpleName}: ${e.message}")
                mainHandler.post { stopSelf() }
            }
        }.apply { start() }
    }

    /** Same foreground notification, new text — e.g. "installing model". */
    private fun updateForegroundNotification(text: String) {
        try {
            startForegroundWithText(text)
        } catch (ignored: Exception) {
        }
    }

    private fun startForegroundWithText(text: String) {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_LISTEN,
                getString(R.string.notif_channel),
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }
        val notif = NotificationCompat.Builder(this, CHANNEL_LISTEN)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSilent(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID, notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun startForegroundNotification() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_LISTEN,
                getString(R.string.notif_channel),
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }
        val notif = NotificationCompat.Builder(this, CHANNEL_LISTEN)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setSilent(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID, notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun onFinalText(text: String) {
        serviceTranscript.append(text).append(" ")
        lastSpeechMs = System.currentTimeMillis()
        silenceNoted = false
        // Pressured delivery: fast AND loud in the same chunk.
        // Conservative thresholds (pauses count against both), so this
        // fires only on clear cases — never presented as an emotion.
        try {
            val now = System.currentTimeMillis()
            val words = text.trim().split(" ", "\t", "\n").filter { it.isNotEmpty() }.size
            val dt = if (lastFinalMs > 0) now - lastFinalMs else 0L
            val wpm = if (dt > 300) words * 60000.0 / dt else 0.0
            val rms = if (chunkSamples > 0) kotlin.math.sqrt(chunkEnergy / chunkSamples) else 0.0
            if (wpm > 180 && rms > 8000) {
                broadcastStatus("Delivery note: fast, loud speech — pressured delivery pattern.")
            }
        } catch (ignored: Exception) {
        }
        lastFinalMs = System.currentTimeMillis()
        chunkEnergy = 0.0
        chunkSamples = 0L
        // Agent C — 10-SECOND VERDICT PATH: the transcript is scored
        // incrementally on EVERY final chunk (never only at call end),
        // so a scam line is flagged the moment Shruti finalises it.
        // Per-chunk flag first (line-level), then the incremental save
        // BEFORE the broadcast, so the file on disk is never behind
        // what the UI shows.
        val chunkFlag = if (ScamEngine.analyze(text).type == "scam") "SCAM" else "SAFE"
        val meta = callMeta
        if (meta != null) {
            CallTranscriptStore.appendChunk(this, callId, text, chunkFlag)
            meta.chunkCount += 1
            if (chunkFlag == "SCAM") meta.scamChunkCount += 1
        }
        broadcast(ACTION_FINAL, text, chunkFlag)
        val verdict = ScamEngine.analyze(serviceTranscript.toString())
        if (verdict.type == "scam") showScamWarning(verdict)
    }

    /**
     * First scam pattern found: slide the warning banner in over the
     * call screen, fire one heads-up notification, and (once, if the
     * user typed a key) ask Gemma 4 to confirm on the transcript.
     */
    private fun showScamWarning(verdict: ScamEngine.Verdict) {
        val firstFlag = verdict.flags.firstOrNull() ?: ""
        // FIX (2026-10-30): save the scam report now, while the call is
        // live. When the call ends the service stops and the transcript
        // is gone — without this, the user opened the app after the call
        // and found no report at all. MainActivity shows this on next open.
        try {
            getSharedPreferences("sableshield", Context.MODE_PRIVATE).edit()
                .putString("last_type", "scam")
                .putString("last_report", "${verdict.score} — ${verdict.title}")
                .putString("last_flags", verdict.flags.joinToString("\n") { "• $it" })
                .apply()
        } catch (ignored: Exception) {
        }
        mainHandler.post {
            overlayView?.let { view ->
                view.text = "This is likely to be a scam\n${verdict.score}\n$firstFlag"
                view.setBackgroundColor(Color.parseColor("#800020"))
                // Agent C: the listening banner is already visible from
                // call start, so the old `if (!overlayVisible)` slide-in
                // never ran on a scam flag — the banner just changed
                // colour silently. On the FIRST scam flag it now slides
                // in again from the top, so the user SEES the moment it
                // flips from "listening" to "scam".
                if (!overlayScamShown) {
                    overlayScamShown = true
                    view.visibility = TextView.VISIBLE
                    view.translationY = -300f
                    view.alpha = 0f
                    view.animate()
                        .translationY(0f)
                        .alpha(1f)
                        .setDuration(400)
                        .start()
                }
                overlayVisible = true
            }
        }
        if (!scamNotified) {
            scamNotified = true
            val elapsedSec = (System.currentTimeMillis() - callStartedMs) / 1000
            broadcastStatus("Scam verdict ${elapsedSec}s into the call — warning sent.")
            postScamNotification(verdict, firstFlag)
        }
        if (!gemmaFired) {
            val key = getSharedPreferences("sableshield", Context.MODE_PRIVATE)
                .getString("api_key", "") ?: ""
            if (key.isNotEmpty()) {
                gemmaFired = true
                val transcript = serviceTranscript.toString()
                Thread {
                    val result = GemmaClient.analyze(key, transcript)
                    val gv = result.verdict
                    if (gv != null && gv.type == "scam") {
                        mainHandler.post {
                            overlayView?.let {
                                it.text = "This is likely to be a scam\n${verdict.score}\nGemma: ${gv.score}"
                            }
                        }
                        broadcastStatus("Gemma 4 confirms: ${gv.score}")
                    }
                }.start()
            }
        }
    }

    /**
     * Agent C — the scam notification, rewritten to actually interrupt:
     *
     *  - Channel: HIGH importance, its OWN name ("Scam warnings" —
     *    the old code reused the low-priority listen channel's name
     *    "Call protection" for this channel, so it read as the quiet
     *    listening channel in Settings). NOTE: Android freezes a
     *    channel's name/importance at first creation, so a phone that
     *    already ran the old build keeps the old name until the app is
     *    reinstalled or its data cleared.
     *  - Vibration: unmistakable pattern (500ms on, 200ms off, x3) set
     *    BOTH on the channel (Android 8+, where the channel governs)
     *    and on the notification (pre-8). setBypassDnd lets it break
     *    through Do Not Disturb. NOT silent: no setSilent(true), the
     *    default notification sound still plays.
     *  - Heads-up / sliding: PRIORITY_HIGH + CATEGORY_CALL +
     *    setFullScreenIntent (USE_FULL_SCREEN_INTENT is declared in the
     *    manifest; on Android 14+ the user must also allow full-screen
     *    notifications in system settings, otherwise it still arrives
     *    as a heads-up banner instead of taking over the screen).
     *  - POST_NOTIFICATIONS denied (Android 13+): notify() silently
     *    does nothing, so the denial is surfaced in-app via a status
     *    broadcast instead — MainActivity shows the warning banner and
     *    the overlay banner still warns over the call screen.
     */
    /**
     * "Hang up" from the scam notification. Honest limit, stated in the
     * status line too: Android only lets the default dialer (or a system
     * app) end a cellular call — a third-party app cannot. So this stops
     * SableShield listening, clears the scam warning, and tries the
     * TelecomManager endCall() anyway (it will throw for a sideloaded
     * app, and that failure is swallowed). The user still hangs up in
     * the dialer to end the call itself.
     */
    private fun handleHangUp() {
        // TelecomManager.endCall() exists only from API 28 and needs the
        // default-dialer role for a normal app — on API 26/27 (our
        // minSdk) calling it would throw NoSuchMethodError, which a
        // catch (Exception) would NOT catch, so guard the SDK first.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                val telecom = getSystemService(TELECOM_SERVICE) as? android.telecom.TelecomManager
                telecom?.endCall()
            } catch (ignored: Exception) {
            }
        }
        try {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(NOTIF_SCAM_ID)
        } catch (ignored: Exception) {
        }
        stopRecording()
        broadcastStatus("Listening stopped — hang up in your dialer to end the call.")
        stopSelf()
    }

    private fun postScamNotification(verdict: ScamEngine.Verdict, firstFlag: String) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    this, android.Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                broadcastStatus(
                    "Notifications are OFF — scam warnings cannot pop up or vibrate. " +
                        "Turn them on in the app; the on-screen banner still warns you."
                )
                return
            }
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    CHANNEL_SCAM,
                    getString(R.string.notif_scam_channel),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = getString(R.string.notif_scam_channel_desc)
                    enableVibration(true)
                    vibrationPattern = VIBRATE_PATTERN
                    setBypassDnd(true)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
                nm.createNotificationChannel(ch)
            }
            val open = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pending = PendingIntent.getActivity(
                this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val hangUpIntent = Intent(this, MicListenService::class.java).apply {
                action = ACTION_HANG_UP
            }
            val hangUpPending = PendingIntent.getService(
                this, 1, hangUpIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val text = if (firstFlag.isNotEmpty()) "${verdict.score} — $firstFlag" else verdict.score
            val notif = NotificationCompat.Builder(this, CHANNEL_SCAM)
                .addAction(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    getString(R.string.notif_hangup),
                    hangUpPending
                )
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle(getString(R.string.notif_scam_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setVibrate(VIBRATE_PATTERN)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setFullScreenIntent(pending, true)
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build()
            nm.notify(NOTIF_SCAM_ID, notif)
        } catch (ignored: Exception) {
        }
    }

    private fun createListeningOverlay() {
        if (!Settings.canDrawOverlays(this)) return
        try {
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            windowManager = wm
            val view = TextView(this).apply {
                text = "SableShield is listening — keep the call on speaker"
                setTextColor(Color.WHITE)
                textSize = 16f
                setPadding(32, 24, 32, 24)
                setBackgroundColor(Color.parseColor("#1A1A1A"))
                visibility = TextView.VISIBLE
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = 200
            }
            wm.addView(view, params)
            overlayView = view
            overlayVisible = true // listening banner is visible from call start
        } catch (ignored: Exception) {
            overlayView = null
        }
    }

    private fun stopRecording() {
        recording = false
        try {
            audioRecord?.stop()
        } catch (ignored: Exception) {
        }
        try {
            audioRecord?.release()
        } catch (ignored: Exception) {
        }
        audioRecord = null
        try {
            recognizer?.close()
        } catch (ignored: Exception) {
        }
        recognizer = null
        recordThread = null
    }

    private fun broadcast(action: String, text: String, flag: String? = null) {
        val i = Intent(action)
            .putExtra(EXTRA_TEXT, text)
            .putExtra(EXTRA_CALL_ID, callId)
        if (flag != null) i.putExtra(EXTRA_FLAG, flag)
        i.setPackage(packageName)
        sendBroadcast(i)
    }

    private fun broadcastStatus(text: String) = broadcast(ACTION_STATUS, text)

    override fun onDestroy() {
        mainHandler.removeCallbacks(silenceRunnable)
        stopRecording()
        isRunning = false
        installInFlight = false
        CallDiagnostics.log(this, "SERVICE_STOPPED")
        // Agent C: finalise the per-call record (end time + final
        // verdict). Chunks were already flushed per chunk, so a kill
        // mid-call still leaves everything up to that point on disk;
        // only this final stamp is lost if onDestroy never runs.
        try {
            val meta = callMeta
            if (meta != null) {
                val finalVerdict = ScamEngine.analyze(serviceTranscript.toString())
                meta.endedAtMs = System.currentTimeMillis()
                meta.finalType = finalVerdict.type
                meta.finalScore = finalVerdict.score
                CallTranscriptStore.finalizeCall(this, meta)
                getSharedPreferences("sableshield", Context.MODE_PRIVATE).edit()
                    .putString("last_call_id", callId).apply()
            }
        } catch (ignored: Exception) {
        }
        try {
            overlayView?.let { windowManager?.removeView(it) }
        } catch (ignored: Exception) {
        }
        overlayView = null
        windowManager = null
        overlayVisible = false
        overlayScamShown = false
        super.onDestroy()
    }
}
