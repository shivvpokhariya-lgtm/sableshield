package com.sableshield.app

import android.Manifest
import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.Date

/**
 * SableShield Android — the main app screen, reached from the shield-only
 * landing page with a slide transition.
 *
 * Theme: exactly like the deployed site (bg #050505, burgundy #800020
 * buttons, hot-pink #FF2E63 accent, /shield hero with the no-sign
 * runner logo, starfield, pill badges). Pure English throughout.
 *
 * First run shows a plain start page: an optional demo, a privacy
 * policy checkbox, and one setup step (permissions + overlay).
 * Once the policy is accepted and mic + overlay are granted, the
 * main screen appears.
 *
 * Two ways to use it live:
 *  1. API KEY + Analyse — paste a Gemini key, paste/type what a caller
 *     said, live Gemma 4 verdict. No key → rule-based verdict.
 *     The key is typed by the user and kept in private app prefs only.
 *  2. LIVE MIC / automatic calls — real call on speaker: on-device
 *     Shruti transcription (English / Hindi / Auto = detect, Hinglish included)
 *     + rule engine, live flags + verdict. On a real call the service
 *     starts automatically and stays silent until the first scam
 *     pattern slides a warning in over the call screen.
 *
 * Plus the fledged loop: call-log permission → recent calls list with
 * contact names → reported numbers flagged → manual report adds numbers
 * to the on-device reported set. Overlay permission lets the live
 * verdict float above the call screen.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var statusText: TextView
    private lateinit var transcriptText: TextView
    private lateinit var flagsText: TextView
    private lateinit var flagsLabel: TextView
    private lateinit var verdictText: TextView
    private lateinit var apiKeyEdit: EditText
    private lateinit var liveTextEdit: EditText
    private lateinit var langGroup: RadioGroup
    private lateinit var recentCallsText: TextView
    private lateinit var reportNumberEdit: EditText
    private lateinit var permissionGate: View
    private lateinit var mainScroll: View
    private lateinit var checklistContainer: LinearLayout
    private lateinit var diagLogText: TextView
    private lateinit var demoCard: View
    private lateinit var demoTranscriptText: TextView
    private lateinit var demoVerdictText: TextView
    private lateinit var demoFlagsText: TextView
    private lateinit var cbPolicy: CheckBox
    private lateinit var gateStatusText: TextView

    private val transcriptBuffer = StringBuilder()

    // Agent C — live transcript + saved calls.
    private lateinit var livePartialText: TextView
    private lateinit var notifWarningText: TextView
    private lateinit var btnEnableNotif: Button
    private lateinit var savedCallsList: LinearLayout
    private val liveLines = mutableListOf<CallTranscriptStore.TranscriptLine>()
    private var currentCallId: String? = null
    private val handler = Handler(Looper.getMainLooper())
    private var flickerAnimator: ValueAnimator? = null
    private var demoRunnable: Runnable? = null

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
            val audioOk = granted[Manifest.permission.RECORD_AUDIO] == true
            postGateStatus(
                if (audioOk) "Permissions granted — finishing setup…"
                else "Live listening needs the mic permission — tap Start again to grant it."
            )
            loadRecentCalls()
            refreshGate()
            refreshChecklist()
        }

    private val serviceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                MicListenService.ACTION_PARTIAL -> {
                    val p = intent.getStringExtra(MicListenService.EXTRA_TEXT) ?: ""
                    intent.getStringExtra(MicListenService.EXTRA_CALL_ID)?.let { currentCallId = it }
                    if (p.isNotEmpty()) {
                        setStatus("Listening: $p")
                        livePartialText.text = "Listening… $p"
                        livePartialText.visibility = View.VISIBLE
                    }
                }
                MicListenService.ACTION_FINAL -> {
                    val text = intent.getStringExtra(MicListenService.EXTRA_TEXT) ?: ""
                    if (text.isEmpty()) return
                    intent.getStringExtra(MicListenService.EXTRA_CALL_ID)?.let { currentCallId = it }
                    val flag = intent.getStringExtra(MicListenService.EXTRA_FLAG)
                        ?: if (ScamEngine.analyze(text).type == "scam") "SCAM" else "SAFE"
                    livePartialText.visibility = View.GONE
                    liveLines.add(
                        CallTranscriptStore.TranscriptLine(
                            CallTranscriptStore.timeLabel(System.currentTimeMillis()),
                            flag,
                            text
                        )
                    )
                    renderTranscript()
                    transcriptBuffer.append(text).append(" ")
                    showVerdict(ScamEngine.analyze(transcriptBuffer.toString()), via = "rules (on-device)")
                }
                MicListenService.ACTION_STATUS -> {
                    val text = intent.getStringExtra(MicListenService.EXTRA_TEXT) ?: ""
                    if (text.startsWith("DIAG:")) {
                        // Diagnostic step — show it in the diagnostics
                        // box, not the user-facing status line.
                        refreshDiagnostics()
                    } else {
                        setStatus(text)
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = getSharedPreferences("sableshield", Context.MODE_PRIVATE)

        statusText = findViewById(R.id.statusText)
        transcriptText = findViewById(R.id.transcriptText)
        flagsText = findViewById(R.id.flagsText)
        flagsLabel = findViewById(R.id.flagsLabel)
        verdictText = findViewById(R.id.verdictText)
        apiKeyEdit = findViewById(R.id.apiKeyEdit)
        liveTextEdit = findViewById(R.id.liveTextEdit)
        langGroup = findViewById(R.id.langGroup)
        recentCallsText = findViewById(R.id.recentCallsText)
        reportNumberEdit = findViewById(R.id.reportNumberEdit)
        permissionGate = findViewById(R.id.permissionGate)
        mainScroll = findViewById(R.id.mainScroll)
        checklistContainer = findViewById(R.id.checklistContainer)
        diagLogText = findViewById(R.id.diagLogText)
        livePartialText = findViewById(R.id.livePartialText)
        notifWarningText = findViewById(R.id.notifWarningText)
        btnEnableNotif = findViewById(R.id.btnEnableNotif)
        savedCallsList = findViewById(R.id.savedCallsList)
        demoCard = findViewById(R.id.demoCard)
        demoTranscriptText = findViewById(R.id.demoTranscriptText)
        demoVerdictText = findViewById(R.id.demoVerdictText)
        demoFlagsText = findViewById(R.id.demoFlagsText)
        cbPolicy = findViewById(R.id.cbPolicy)
        gateStatusText = findViewById(R.id.gateStatusText)

        apiKeyEdit.setText(prefs.getString("api_key", ""))
        val savedLang = prefs.getString("lang", ModelDownloader.LANG_AUTO)
        findViewById<RadioButton>(
            when (savedLang) {
                ModelDownloader.LANG_HI -> R.id.rbHindi
                ModelDownloader.LANG_EN -> R.id.rbEnglish
                else -> R.id.rbAuto
            }
        ).isChecked = true

        langGroup.setOnCheckedChangeListener { _, checkedId ->
            val lang = when (checkedId) {
                R.id.rbHindi -> ModelDownloader.LANG_HI
                R.id.rbEnglish -> ModelDownloader.LANG_EN
                else -> ModelDownloader.LANG_AUTO
            }
            prefs.edit().putString("lang", lang).apply()
            setStatus("Language: $lang — listening will use this language hint.")
        }

        findViewById<Button>(R.id.btnDownload).setOnClickListener { downloadModel() }
        findViewById<Button>(R.id.btnStart).setOnClickListener { startListening() }
        findViewById<Button>(R.id.btnStop).setOnClickListener { stopAll() }
        findViewById<Button>(R.id.btnAnalyse).setOnClickListener { analyseTypedText() }
        findViewById<Button>(R.id.btnPermissions).setOnClickListener { requestPermissionsIfNeeded() }
        findViewById<Button>(R.id.btnOverlay).setOnClickListener { requestOverlay() }
        findViewById<Button>(R.id.btnRefreshCalls).setOnClickListener { loadRecentCalls() }
        findViewById<Button>(R.id.btnReport).setOnClickListener { reportNumber() }
        findViewById<Button>(R.id.btnHangUp).setOnClickListener { hangUp() }
        findViewById<Button>(R.id.btnRefreshSaved).setOnClickListener { loadSavedCalls() }
        btnEnableNotif.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if (shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) ||
                    !prefs.getBoolean("notif_asked", false)
                ) {
                    prefs.edit().putBoolean("notif_asked", true).apply()
                    permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                } else {
                    startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                        }
                    )
                }
            }
        }
        findViewById<Button>(R.id.btnReportScam).setOnClickListener { reportNumber() }

        // Start page buttons: optional demo, then the setup process
        // (policy accept -> permissions -> overlay -> main screen).
        findViewById<Button>(R.id.btnShowDemo).setOnClickListener { showDemoCard() }
        findViewById<Button>(R.id.btnStartUsing).setOnClickListener { startSetup() }
        findViewById<Button>(R.id.btnDemoScam).setOnClickListener {
            playDemo(DemoScripts.SCAM_LINES)
        }
        findViewById<Button>(R.id.btnDemoSafe).setOnClickListener {
            playDemo(DemoScripts.SAFE_LINES)
        }

        // Site load sequence: nav drops in first (1.2s), then /shield rises
        // after it (0.8s delay, 1.6s), then tagline (1.6s), badges (2.1s),
        // overlay lines (2.6s) follow in slow stages.
        val navRow = findViewById<View>(R.id.navRow)
        val heroRow = findViewById<View>(R.id.heroRow)
        val taglineText = findViewById<View>(R.id.taglineText)
        val badgesRow = findViewById<View>(R.id.badgesRow)
        val overlaysRow = findViewById<View>(R.id.overlaysRow)
        fadeUp(navRow, delayMs = 0, durationMs = 1200, fromYdp = -16f)
        fadeUp(heroRow, delayMs = 800, durationMs = 1600, fromYdp = 24f)
        fadeUp(taglineText, delayMs = 1600, durationMs = 1600, fromYdp = 24f)
        fadeUp(badgesRow, delayMs = 2100, durationMs = 1600, fromYdp = 24f)
        fadeUp(overlaysRow, delayMs = 2600, durationMs = 1600, fromYdp = 24f)

        // Hero wordmark: white melting into light silver, like the site's
        // .shield-gradient (white -> #E6E6E6 at 45% -> #C0C0C0).
        val heroText = findViewById<TextView>(R.id.heroText)
        heroText.post {
            heroText.paint.shader = LinearGradient(
                0f, 0f, heroText.width.toFloat(), 0f,
                intArrayOf(
                    Color.WHITE,
                    Color.parseColor("#E6E6E6"),
                    Color.parseColor("#C0C0C0")
                ),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
            heroText.invalidate()
        }

        refreshGate()

        // Opened from the "call in progress" notification, or the
        // automatic trampoline path: start at once.
        if (intent?.action == CallStateReceiver.ACTION_START_LISTENING) {
            startListening()
        }
    }

    private fun fadeUp(view: View, delayMs: Long, durationMs: Long, fromYdp: Float) {
        val density = resources.displayMetrics.density
        view.alpha = 0f
        view.translationY = fromYdp * density
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(delayMs)
            .setDuration(durationMs)
            .start()
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter().apply {
            addAction(MicListenService.ACTION_PARTIAL)
            addAction(MicListenService.ACTION_FINAL)
            addAction(MicListenService.ACTION_STATUS)
        }
        ContextCompat.registerReceiver(
            this, serviceReceiver, filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        loadRecentCalls()
        refreshGate()
        refreshChecklist()
        checkNotifPermission()
        restoreLiveTranscript()
        loadSavedCalls()
        // FIX (2026-10-30): show the last call's scam report here. The
        // service saves it the moment a scam is detected (see
        // MicListenService.showScamWarning), so it survives the call
        // ending and the service stopping.
        val lastReport = prefs.getString("last_report", "")
        if (!lastReport.isNullOrEmpty() && mainScroll.visibility == View.VISIBLE) {
            verdictText.text = "Last call report\n$lastReport"
            if (prefs.getString("last_type", "") == "scam") {
                verdictText.setBackgroundResource(R.drawable.verdict_scam_bg)
            }
            val lastFlags = prefs.getString("last_flags", "")
            if (!lastFlags.isNullOrEmpty()) {
                flagsLabel.text = "Red flags detected"
                flagsText.text = lastFlags
            }
        }
    }

    override fun onPause() {
        try {
            unregisterReceiver(serviceReceiver)
        } catch (ignored: Exception) {
        }
        demoRunnable?.let { handler.removeCallbacks(it) }
        demoRunnable = null
        super.onPause()
    }

    // ---------- permissions page (gate) ----------

    private fun refreshGate() {
        // Opened from the call notification with the mic ready: the
        // user tapped to start listening, so never block that path.
        if (intent?.action == CallStateReceiver.ACTION_START_LISTENING &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        ) {
            mainScroll.visibility = View.VISIBLE
            hideGate()
            return
        }
        // Setup is complete once: policy accepted + mic granted +
        // overlay on. Until then the start page is all the user sees
        // (the main screen stays hidden behind it). Completing here
        // (not only in startSetup) covers the overlay Settings
        // round-trip, after which no second tap is needed.
        val setupDone = prefs.getBoolean("policy_accepted", false) &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED &&
            Settings.canDrawOverlays(this)
        if (setupDone) {
            if (!prefs.getBoolean("setup_complete", false)) {
                prefs.edit().putBoolean("setup_complete", true).apply()
            }
            mainScroll.visibility = View.VISIBLE
            hideGate()
        } else {
            mainScroll.visibility = View.GONE
            if (prefs.getBoolean("demo_shown", false)) {
                demoCard.visibility = View.VISIBLE
            }
            permissionGate.alpha = 1f
            permissionGate.translationY = 0f
            permissionGate.visibility = View.VISIBLE
        }
    }

    private fun hideGate() {
        if (permissionGate.visibility != View.VISIBLE) return
        permissionGate.animate()
            .alpha(0f)
            .translationY(-100f)
            .setDuration(300)
            .withEndAction { permissionGate.visibility = View.GONE }
            .start()
    }

    // ---------- start page: demo + setup ----------

    private fun postGateStatus(msg: String) {
        if (permissionGate.visibility == View.VISIBLE) gateStatusText.text = msg
        else setStatus(msg)
    }

    private fun showDemoCard() {
        prefs.edit().putBoolean("demo_shown", true).apply()
        demoCard.visibility = View.VISIBLE
        gateStatusText.text = "Demo ready — tap a demo call above."
    }

    private fun startSetup() {
        if (!cbPolicy.isChecked) {
            gateStatusText.text = "Accept the privacy policy to continue."
            return
        }
        prefs.edit().putBoolean("policy_accepted", true).apply()
        val missing = allPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            gateStatusText.text = "Granting permissions…"
            permissionLauncher.launch(missing.toTypedArray())
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            gateStatusText.text = "One more step: allow display over other apps."
            requestOverlay()
            return
        }
        completeSetup()
    }

    private fun completeSetup() {
        prefs.edit().putBoolean("setup_complete", true).apply()
        mainScroll.visibility = View.VISIBLE
        hideGate()
        setStatus("Setup complete — SableShield guards every call.")
        refreshChecklist()
        // DIRECT LISTENING: install the bundled voice model at once,
        // so a call after this needs no Download tap at all.
        installMissingModels()
    }

    private fun playDemo(lines: List<Pair<String, String>>) {
        demoRunnable?.let { handler.removeCallbacks(it) }
        val shown = StringBuilder()
        demoTranscriptText.text = ""
        demoVerdictText.text = "Listening…"
        demoVerdictText.setBackgroundResource(R.drawable.card_bg)
        demoFlagsText.text = ""
        demoFlagsText.setTextColor(ContextCompat.getColor(this, R.color.flag))
        var i = 0
        val step = object : Runnable {
            override fun run() {
                if (i >= lines.size) {
                    showDemoVerdict(ScamEngine.analyze(shown.toString()))
                    demoRunnable = null
                    return
                }
                val (who, text) = lines[i]
                shown.append(who).append(": ").append(text).append(" ")
                demoTranscriptText.text = shown.toString()
                i++
                demoRunnable = this
                handler.postDelayed(this, 1400)
            }
        }
        demoRunnable = step
        handler.post(step)
    }

    private fun showDemoVerdict(v: ScamEngine.Verdict) {
        demoVerdictText.text = "${v.title}\n${v.score}\n${v.sub}"
        if (v.type == "scam") {
            demoVerdictText.setBackgroundResource(R.drawable.verdict_scam_bg)
            demoFlagsText.setTextColor(ContextCompat.getColor(this, R.color.flag))
            demoFlagsText.text = v.flags.joinToString("\n") { "• $it" }
        } else {
            demoVerdictText.setBackgroundResource(R.drawable.verdict_safe_bg)
            demoFlagsText.setTextColor(ContextCompat.getColor(this, R.color.safe_text))
            demoFlagsText.text = v.safe.joinToString("\n") { "• $it" }
        }
    }

    // ---------- permissions ----------

    private fun allPermissions(): List<String> {
        val list = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.READ_CONTACTS
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return list
    }

    private fun requestPermissionsIfNeeded() {
        val missing = allPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
    }

    private fun requestOverlay() {
        if (Settings.canDrawOverlays(this)) {
            setStatus("Overlay permission is on — the live verdict will appear above the call screen.")
        } else {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }
    }

    // ---------- call auto-start checklist + diagnostics ----------

    /**
     * First-run checklist: every gate auto-start needs, checked live
     * from CallStartGates (the same evaluation the receiver uses), each
     * missing row deep-linking to the exact settings page that fixes it.
     * Refreshed on every resume, so returning from a settings page
     * updates the ticks with no second tap.
     */
    private fun refreshChecklist() {
        if (!::checklistContainer.isInitialized) return
        val gates = CallStartGates.evaluate(this)
        checklistContainer.removeAllViews()
        addChecklistRow(
            "Microphone — listening needs it",
            gates.mic,
            "Grant the mic permission.",
            "Grant"
        ) { permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO)) }
        addChecklistRow(
            "Phone state — detects incoming and answered calls",
            gates.phoneState,
            "Grant phone-state permission, or no call is ever seen.",
            "Grant"
        ) { permissionLauncher.launch(arrayOf(Manifest.permission.READ_PHONE_STATE)) }
        addChecklistRow(
            "Notifications — call alerts and tap-to-start",
            gates.notifications,
            "Without it the fallback notification is invisible.",
            "Grant"
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            } else {
                startActivity(CallStartGates.notificationSettingsIntent(this))
            }
        }
        addChecklistRow(
            "Display over other apps — auto-start + verdict banner",
            gates.overlay,
            "Needed to open the listener when a call starts.",
            "Enable"
        ) { startActivity(CallStartGates.overlaySettingsIntent(this)) }
        if (!gates.overlay && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            addChecklistHint(
                "If the overlay switch is greyed out, this is a sideloaded app under " +
                    "\"restricted settings\": open App info → ⋮ → Allow restricted settings, then come back."
            ) { startActivity(CallStartGates.appInfoIntent(this)) }
        }
        addChecklistRow(
            "Full-screen intent — auto-start on Android 15",
            gates.fullScreenIntent,
            if (Build.VERSION.SDK_INT >= 34)
                "Sideloaded apps have this OFF by default. Without it, Android 15 cannot open the listener on a call — only a tap notification appears."
            else
                "Not needed below Android 14.",
            "Enable"
        ) {
            if (Build.VERSION.SDK_INT >= 34) {
                startActivity(CallStartGates.fullScreenIntentSettingsIntent(this))
            }
        }
        addChecklistRow(
            "Ignore battery optimisation — keeps call detection alive",
            gates.batteryOptimizedIgnored,
            "Without it the system may defer call detection, and the service cannot start from the background.",
            "Allow"
        ) { startActivity(CallStartGates.batterySettingsIntent(this)) }
        addChecklistRow(
            "Voice model ready" +
                if (gates.modelMissing.isNotEmpty()) " (missing: ${gates.modelMissing.joinToString(", ")})" else "",
            gates.modelReady,
            "The model installs itself from the app; without it listening starts late, mid-call.",
            "Install"
        ) { installMissingModels { refreshChecklist() } }

        val summary = TextView(this).apply {
            text = if (gates.allReady) {
                "Auto-start: READY — the next call starts listening by itself."
            } else if (gates.autoStartPossible) {
                "Auto-start: PARTIAL — calls will start listening, but fix the ✗ rows for the full path."
            } else {
                "Auto-start: NOT READY — fix the ✗ rows above, or calls will only show a tap notification."
            }
            textSize = 14f
            setTextColor(
                ContextCompat.getColor(
                    this@MainActivity,
                    if (gates.allReady) R.color.safe_text else R.color.flag
                )
            )
            setPadding(0, dp(16), 0, 0)
        }
        checklistContainer.addView(summary)
        refreshDiagnostics()
    }

    private fun addChecklistRow(
        label: String,
        ok: Boolean,
        hint: String,
        fixLabel: String,
        onFix: () -> Unit
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(10))
        }
        val mark = TextView(this).apply {
            text = if (ok) "✓" else "✗"
            textSize = 18f
            setTextColor(
                ContextCompat.getColor(
                    this@MainActivity,
                    if (ok) R.color.safe_text else R.color.flag
                )
            )
        }
        // NOTE: local must not be named `text` — inside apply{} that name
        // resolves to the local being declared, not TextView.text, and
        // fails to compile ("val cannot be reassigned").
        val labelView = TextView(this).apply {
            text = label + if (!ok) "\n$hint" else ""
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text2))
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginStart = dp(12) }
        }
        row.addView(mark)
        row.addView(labelView)
        if (!ok) {
            val fix = Button(this).apply {
                text = fixLabel
                textSize = 12f
                setOnClickListener { onFix() }
            }
            row.addView(fix)
        }
        checklistContainer.addView(row)
    }

    /** Hint line with a button (e.g. the restricted-settings App info link). */
    private fun addChecklistHint(hint: String, onOpen: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(10))
        }
        // NOTE: local must not be named `text` — see addChecklistRow above.
        val hintView = TextView(this).apply {
            text = hint
            textSize = 13f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.muted))
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginStart = dp(30) }
        }
        val open = Button(this).apply {
            text = "App info"
            textSize = 12f
            setOnClickListener { onOpen() }
        }
        row.addView(hintView)
        row.addView(open)
        checklistContainer.addView(row)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    /** Last call-start diagnostic lines, newest last. */
    private fun refreshDiagnostics() {
        if (!::diagLogText.isInitialized) return
        val log = CallDiagnostics.read(this)
        diagLogText.text = log.ifEmpty { getString(R.string.diag_empty) }
    }

    private fun selectedLang(): String =
        when (langGroup.checkedRadioButtonId) {
            R.id.rbHindi -> ModelDownloader.LANG_HI
            R.id.rbEnglish -> ModelDownloader.LANG_EN
            else -> ModelDownloader.LANG_AUTO
        }

    private fun currentApiKey(): String {
        val key = apiKeyEdit.text.toString().trim()
        prefs.edit().putString("api_key", key).apply()
        return key
    }

    // ---------- model download ----------

    private fun downloadModel() {
        val lang = selectedLang()
        if (lang == ModelDownloader.LANG_AUTO) {
            // Auto needs both models; download whichever is missing,
            // one after the other.
            val missing = listOf(ModelDownloader.LANG_EN, ModelDownloader.LANG_HI)
                .filter { !ModelDownloader.isDownloaded(this, it) }
            if (missing.isEmpty()) {
                setStatus("Voice model is already set up — tap Start.")
                return
            }
            downloadOneThenRest(missing)
            return
        }
        if (ModelDownloader.isDownloaded(this, lang)) {
            setStatus("Voice model is already set up — tap Start.")
            return
        }
        setStatus("Downloading model ($lang, ~40MB)…")
        ModelDownloader.download(
            this, lang,
            onProgress = { p -> if (p >= 0) setStatus("Model download: $p%") },
            onDone = { ok, msg -> setStatus(if (ok) "Model ready ($lang) — tap Start." else msg) }
        )
    }

    private fun downloadOneThenRest(remaining: List<String>) {
        if (remaining.isEmpty()) {
            setStatus("Models ready (English + Hindi) — tap Start.")
            return
        }
        val lang = remaining.first()
        setStatus("Downloading model ($lang, ~40MB)…")
        ModelDownloader.download(
            this, lang,
            onProgress = { p -> if (p >= 0) setStatus("Model download ($lang): $p%") },
            onDone = { ok, msg ->
                if (ok) downloadOneThenRest(remaining.drop(1))
                else setStatus(msg)
            }
        )
    }

    // ---------- bundled voice model (no download needed) ----------

    private var installingModels = false

    private fun installMissingModels(onDone: (() -> Unit)? = null) {
        val lang = selectedLang()
        val missing = when (lang) {
            ModelDownloader.LANG_HI -> listOf(ModelDownloader.LANG_HI)
            ModelDownloader.LANG_EN -> listOf(ModelDownloader.LANG_EN)
            else -> listOf(ModelDownloader.LANG_EN, ModelDownloader.LANG_HI)
        }.filter { !ModelDownloader.isDownloaded(this, it) }
        if (missing.isEmpty()) {
            onDone?.invoke()
            return
        }
        if (installingModels) return
        installingModels = true
        setStatus("Setting up voice model from the app itself (no download needed)…")
        installNextModel(missing, onDone)
    }

    private fun installNextModel(remaining: List<String>, onDone: (() -> Unit)?) {
        if (remaining.isEmpty()) {
            installingModels = false
            setStatus("Voice model ready — listening can start directly.")
            onDone?.invoke()
            return
        }
        ModelDownloader.installBundled(this, remaining.first()) { ok, msg ->
            if (ok) installNextModel(remaining.drop(1), onDone)
            else {
                installingModels = false
                setStatus("Bundled model failed: $msg — tap Download to fetch it online.")
            }
        }
    }

    // ---------- live mic ----------

    private fun startListening() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            setStatus("Grant the mic permission first.")
            requestPermissionsIfNeeded()
            return
        }
        val lang = selectedLang()
        val ready = when (lang) {
            ModelDownloader.LANG_HI -> ModelDownloader.isDownloaded(this, ModelDownloader.LANG_HI)
            ModelDownloader.LANG_EN -> ModelDownloader.isDownloaded(this, ModelDownloader.LANG_EN)
            else -> ModelDownloader.isDownloaded(this, ModelDownloader.LANG_EN) ||
                ModelDownloader.isDownloaded(this, ModelDownloader.LANG_HI)
        }
        if (!ready) {
            // DIRECT LISTENING: never block on a Download tap — install
            // the bundled model, then start listening automatically.
            installMissingModels { startListeningService(lang) }
            return
        }
        startListeningService(lang)
    }

    // Fresh listen = fresh session: transcript, flags AND verdict all
    // reset together. The old code reset the flags box here but left the
    // previous call's verdict on screen, so after stop the verdict said
    // one thing and the flags box said "will appear here" — and on stop
    // neither is touched, so both keep the last result together.
    private fun startListeningService(lang: String) {
        liveLines.clear()
        livePartialText.visibility = View.GONE
        transcriptBuffer.clear()
        transcriptText.text = getString(R.string.transcript_hint)
        flagsText.text = getString(R.string.flags_hint)
        verdictText.text = getString(R.string.verdict_hint)
        verdictText.setBackgroundResource(R.drawable.card_bg)
        stopFlicker()
        ContextCompat.startForegroundService(this, MicListenService.startIntent(this, lang))
        setStatus("Listening started… keep the call on speaker.")
    }

    private fun stopAll() {
        handler.removeCallbacksAndMessages(null)
        stopService(Intent(this, MicListenService::class.java))
        setStatus(getString(R.string.status_idle))
        handler.postDelayed({ loadSavedCalls() }, 1000)
    }

    private fun hangUp() {
        handler.removeCallbacksAndMessages(null)
        stopService(Intent(this, MicListenService::class.java))
        stopFlicker()
        setStatus("Call ended.")
        handler.postDelayed({ loadSavedCalls() }, 1000)
    }


    // ---------- typed-text analysis (API key → Gemma, else rules) ----------

    private fun analyseTypedText() {
        val text = liveTextEdit.text.toString().trim()
        if (text.isEmpty()) {
            setStatus("Type or paste what the caller said first.")
            return
        }
        val key = currentApiKey()
        if (key.isEmpty()) {
            showVerdict(ScamEngine.analyze(text), via = "rules (no key)")
            return
        }
        setStatus("Analysing with Gemma 4…")
        Thread {
            val result = GemmaClient.analyze(key, text)
            runOnUiThread {
                if (result.verdict != null) {
                    showVerdict(result.verdict, via = "Gemma 4 live")
                } else {
                    setStatus("Gemma failed (${result.error}) — showing the rule-based verdict.")
                    showVerdict(ScamEngine.analyze(text), via = "rules (fallback)")
                }
            }
        }.start()
    }

    // ---------- recent calls + reported numbers ----------

    private fun normalizeNumber(raw: String): String =
        raw.filter { it.isDigit() }.takeLast(10)

    private fun reportedNumbers(): MutableSet<String> =
        prefs.getStringSet("reported_numbers", emptySet())?.toMutableSet() ?: mutableSetOf()

    private fun loadRecentCalls() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALL_LOG)
            != PackageManager.PERMISSION_GRANTED
        ) {
            recentCallsText.text = "Grant the call log permission — then recent calls will appear."
            return
        }
        val reported = reportedNumbers()
        val lines = mutableListOf<String>()
        try {
            val cursor = contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(
                    CallLog.Calls.NUMBER,
                    CallLog.Calls.CACHED_NAME,
                    CallLog.Calls.TYPE,
                    CallLog.Calls.DATE
                ),
                null, null,
                "${CallLog.Calls.DATE} DESC"
            )
            cursor?.use {
                val numIdx = it.getColumnIndex(CallLog.Calls.NUMBER)
                val nameIdx = it.getColumnIndex(CallLog.Calls.CACHED_NAME)
                val typeIdx = it.getColumnIndex(CallLog.Calls.TYPE)
                val dateIdx = it.getColumnIndex(CallLog.Calls.DATE)
                while (it.moveToNext() && lines.size < 20) {
                    val number = if (numIdx >= 0) it.getString(numIdx) ?: "" else ""
                    val name = if (nameIdx >= 0) it.getString(nameIdx) else null
                    val type = when (if (typeIdx >= 0) it.getInt(typeIdx) else -1) {
                        CallLog.Calls.INCOMING_TYPE -> "Incoming"
                        CallLog.Calls.OUTGOING_TYPE -> "Outgoing"
                        CallLog.Calls.MISSED_TYPE -> "Missed"
                        else -> "Call"
                    }
                    val date = if (dateIdx >= 0) {
                        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                            .format(Date(it.getLong(dateIdx)))
                    } else ""
                    val display = if (!name.isNullOrEmpty()) "$name ($number)" else number
                    val flag = if (normalizeNumber(number) in reported) " — REPORTED SCAM" else ""
                    lines.add("$type · $display · $date$flag")
                }
            }
        } catch (e: SecurityException) {
            recentCallsText.text = "Call log permission was not granted."
            return
        } catch (e: Exception) {
            recentCallsText.text = "Recent calls could not be loaded — tap Refresh again."
            return
        }
        recentCallsText.text =
            if (lines.isEmpty()) "No recent calls found."
            else lines.joinToString("\n")
    }

    private fun reportNumber() {
        var raw = reportNumberEdit.text.toString().trim()
        if (raw.isEmpty()) {
            raw = prefs.getString("last_caller", "") ?: ""
        }
        val normalized = normalizeNumber(raw)
        if (normalized.length < 10) {
            setStatus("Enter the full number to report, or wait for a call first.")
            return
        }
        val set = reportedNumbers()
        set.add(normalized)
        prefs.edit().putStringSet("reported_numbers", set).apply()
        setStatus("Number reported ($normalized) — it will now show a REPORTED SCAM flag in recent calls.")
        reportNumberEdit.text.clear()
        loadRecentCalls()
    }

    // ---------- verdict UI ----------

    private fun showVerdict(v: ScamEngine.Verdict, via: String) {
        verdictText.text = "${v.title}\n${v.score}\n${v.sub}\n(via $via)"
        if (v.type == "scam") {
            verdictText.setBackgroundResource(R.drawable.verdict_scam_bg)
            flagsLabel.text = "Red flags detected"
            flagsLabel.setTextColor(ContextCompat.getColor(this, R.color.flag))
            flagsText.setTextColor(ContextCompat.getColor(this, R.color.flag))
            flagsText.text = v.flags.joinToString("\n") { "• $it" }
            startFlicker()
        } else {
            verdictText.setBackgroundResource(R.drawable.verdict_safe_bg)
            flagsLabel.text = "Why this looks safe"
            flagsLabel.setTextColor(ContextCompat.getColor(this, R.color.safe_text))
            flagsText.setTextColor(ContextCompat.getColor(this, R.color.text2))
            flagsText.text = v.safe.joinToString("\n") { "• $it" }
            stopFlicker()
        }
    }

    // Site .synth-verdict title flicker (synthFlicker, 4.2s): a broken
    // neon sign — brief dips and shifts, looping while a scam verdict shows.
    private fun startFlicker() {
        stopFlicker()
        flickerAnimator = ValueAnimator.ofFloat(
            1f, 0.55f, 1f, 0.85f, 1f, 0.65f, 1f, 0.9f, 1f
        ).apply {
            duration = 4200
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { verdictText.alpha = it.animatedValue as Float }
            start()
        }
    }

    private fun stopFlicker() {
        flickerAnimator?.cancel()
        flickerAnimator = null
        verdictText.alpha = 1f
    }

    private fun setStatus(msg: String) {
        statusText.text = msg
    }

    // ---------- Agent C: live transcript, notification warning, saved calls ----------

    private fun renderTranscript() {
        val sb = SpannableStringBuilder()
        for (line in liveLines) {
            val start = sb.length
            sb.append("[${line.timeLabel}] ${line.flag} | ${line.text}\n")
            val flagEnd = start + "[${line.timeLabel}] ${line.flag}".length
            sb.setSpan(
                ForegroundColorSpan(
                    ContextCompat.getColor(
                        this,
                        if (line.flag == "SCAM") R.color.flag else R.color.safe_text
                    )
                ),
                start, flagEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        transcriptText.text = sb
        // Auto-scroll to the newest line: the transcript grows downwards
        // and the newest chunk is the one the user needs to see.
        (mainScroll as? ScrollView)?.post {
            (mainScroll as ScrollView).fullScroll(View.FOCUS_DOWN)
        }
    }

    private fun restoreLiveTranscript() {
        if (liveLines.isNotEmpty()) return
        val id = currentCallId ?: prefs.getString("current_call_id", null) ?: return
        val lines = CallTranscriptStore.readLines(this, id)
        if (lines.isEmpty()) return
        currentCallId = id
        liveLines.addAll(lines)
        transcriptBuffer.clear()
        lines.forEach { transcriptBuffer.append(it.text).append(" ") }
        renderTranscript()
        showVerdict(ScamEngine.analyze(transcriptBuffer.toString()), via = "rules (on-device)")
    }

    private fun checkNotifPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            notifWarningText.visibility = View.GONE
            btnEnableNotif.visibility = View.GONE
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        val systemOn = NotificationManagerCompat.from(this).areNotificationsEnabled()
        if (granted && systemOn) {
            notifWarningText.visibility = View.GONE
            btnEnableNotif.visibility = View.GONE
        } else {
            notifWarningText.visibility = View.VISIBLE
            btnEnableNotif.visibility = View.VISIBLE
            notifWarningText.text = getString(R.string.notif_denied_warning)
        }
    }

    private fun loadSavedCalls() {
        savedCallsList.removeAllViews()
        val calls = CallTranscriptStore.listCalls(this)
        if (calls.isEmpty()) {
            savedCallsList.addView(TextView(this).apply {
                text = getString(R.string.saved_empty)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.muted))
                textSize = 14f
                setPadding(0, 8, 0, 8)
            })
            return
        }
        val dateFmt = SimpleDateFormat("d MMM, HH:mm", Locale.getDefault())
        for (call in calls) {
            val meta = call.meta
            val lineCount = CallTranscriptStore.readLines(this, meta.callId).size
            val verdict = when {
                meta.endedAtMs == null -> "INTERRUPTED"
                meta.finalType == "scam" -> "SCAM ${meta.finalScore ?: ""}"
                meta.finalType != null -> "SAFE"
                else -> "IN PROGRESS"
            }
            val label = "${dateFmt.format(Date(meta.startedAtMs))} · $verdict · $lineCount lines" +
                (meta.number?.let { " · $it" } ?: "")
            val btn = Button(this).apply {
                text = label
                setBackgroundResource(R.drawable.btn_dark)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text))
                textSize = 13f
                isAllCaps = false
                gravity = android.view.Gravity.START
                setPadding(32, 24, 32, 24)
            }
            btn.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 16 }
            btn.setOnClickListener { openSavedCall(call) }
            savedCallsList.addView(btn)
        }
    }

    private fun openSavedCall(call: CallTranscriptStore.SavedCall) {
        val meta = call.meta
        val lines = CallTranscriptStore.readLines(this, meta.callId)
        val dateFmt = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault())
        val header = StringBuilder()
        header.append("Started: ").append(dateFmt.format(Date(meta.startedAtMs))).append("\n")
        meta.number?.let { header.append("Number: ").append(it).append("\n") }
        if (meta.lang.isNotEmpty()) header.append("Language: ").append(meta.lang).append("\n")
        val endedAt = meta.endedAtMs
        if (endedAt != null) {
            header.append("Ended: ").append(dateFmt.format(Date(endedAt))).append("\n")
            header.append("Verdict: ").append(meta.finalType ?: "—")
                .append(" ").append(meta.finalScore ?: "").append("\n")
        } else {
            header.append("Ended: — (call interrupted — everything up to that point is saved)\n")
        }
        header.append("Lines: ").append(lines.size).append("\n\n")
        val body = TextView(this).apply {
            text = header.toString() +
                lines.joinToString("\n") { "[${it.timeLabel}] ${it.flag} | ${it.text}" }
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text))
            textSize = 14f
            setPadding(48, 32, 48, 32)
        }
        val scroll = ScrollView(this).apply { addView(body) }
        AlertDialog.Builder(this)
            .setTitle("Saved call transcript")
            .setView(scroll)
            .setPositiveButton("Close", null)
            .show()
    }
}
