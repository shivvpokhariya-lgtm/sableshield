# SableShield Android — on-device test checklist (Agent D)
# Run on a REAL phone (emulator cannot test real calls). Tick each item
# Pass / Fail / Not run, with the observed value. Expected values are
# grounded in the base code (MainActivity / MicListenService /
# CallStateReceiver / ScamEngine / ModelDownloader, 2026-12-08).

## A. Install & first launch
- [ ] A1  APK installs (sideload), app icon + label appear.
- [ ] A2  App opens to LandingActivity (shield-only front door, one button).
- [ ] A3  No crash on first open; no model files needed to reach the landing page.
- [ ] A4  Tap through to MainActivity: demo card + privacy-policy checkbox
          + setup step visible (gate), main screen hidden until setup done.

## B. Landing -> setup / permissions flow
- [ ] B1  Policy unchecked + Start -> "Accept the privacy policy to continue."
- [ ] B2  Policy checked + Start -> system permission prompts appear:
          Mic, Phone state, Call log, Contacts, Notifications (Android 13+).
- [ ] B3  Deny Mic -> status says live listening needs mic; tap Start again
          re-asks (does not silently proceed).
- [ ] B4  Grant all -> overlay-permission step appears ("allow display over
          other apps"); grant in Settings -> setup completes, main screen
          appears, status "Setup complete — SableShield guards every call."
- [ ] B5  Deny overlay -> app still works for demo/API-key modes; call
          auto-start falls back to tap-to-start notification (see E3).
- [ ] B6  Reopen app after setup -> main screen straight away
          (`setup_complete` persisted), no re-asking.

## C. Demo scripts (no phone call, no model, no key needed)
- [ ] C1  Demo: Scam call -> lines appear one by one (~1.4 s apart),
          transcript builds, final verdict EXACTLY:
          "SCAM SIGNALS FOUND — BE CAREFUL" / "90% SCAM RISK" / 3 flags
          (OTP, urgency/threat, do-not-tell). FAIL if it shows 94%.
- [ ] C2  Demo: Safe call -> EXPECTED (per README) "LOW RISK" / safe.
          KNOWN BASE DEFECT (verified 2026-12-08 by exact engine port):
          the line "No, I do not need any OTP, password, or PIN" trips the
          OTP (+40) and password/PIN (+30) rules, so the base shows
          "75% SCAM RISK" with 2 flags. Record the actual value; a PASS
          here means the defect was fixed (reworded safe line or negation
          handling in ScamEngine), not that the harness expectation moved.
- [ ] C3  Demo transcript shows chunk-by-chunk (each line appended, not
          all at once); verdict appears only after the last line.
- [ ] C4  Rotate the phone mid-demo -> demo continues / restarts cleanly,
          no crash, no duplicated lines (record actual behaviour).

## D. API key + Analyse (needs a Gemini key; network)
- [ ] D1  Blank key + pasted scam text -> rule-based verdict, labelled
          "rules (no key)".
- [ ] D2  Valid key + pasted text -> Gemma 4 verdict; invalid key -> falls
          back to rules, labelled "rules (fallback)", no crash.
- [ ] D3  Key is NOT visible in logs / is stored only in private prefs.

## E. Simulated incoming call — auto-start
- [ ] E1  Setup complete (mic + model + overlay granted), then simulate an
          incoming call (second phone, or `adb shell telecom` / test call):
          on OFFHOOK the mic service starts by itself — status shows
          listening, NO tap needed, call screen unchanged (trampoline).
- [ ] E2  Same, but on Android 15+: background-activity start is banned —
          the full-screen-intent notification must appear and open the
          trampoline when tapped/allowed.
- [ ] E3  Missing model OR missing overlay -> high-priority tap-to-start
          notification appears on call start (title/text per strings;
          model-missing variant says the model "installs itself").
- [ ] E4  On call end (IDLE) the service stops itself and the call
          notification is cancelled (no lingering notification / mic icon).

## F. Live mic — notification timing + vibration
- [ ] F1  Live scam speech on speakerphone -> overlay warning banner slides
          in over the call screen at the FIRST scam pattern (not at call
          end), showing score + first flag; banner animates (~400 ms).
- [ ] F2  Same moment: ONE heads-up scam notification fires (high priority,
          CATEGORY_ALARM). Record the delay from first scam line to
          notification (target: immediate, same second as the banner).
- [ ] F3  VIBRATION: base code has NO vibration call anywhere
          (no Vibrator, no setVibrate on either notification). Expected
          result on the base: NO vibration. If vibration is required, that
          is a feature gap to build, not a test failure — record it as such.
- [ ] F4  Only ONE scam notification per call (scamNotified flag); a second
          scam pattern does not re-notify.
- [ ] F5  Gemma key present -> Gemma confirm fires ONCE, overlay updates to
          "Gemma: <score>" if Gemma agrees it is a scam.

## G. Transcript — chunk-by-chunk + saved incrementally
- [ ] G1  Live listening: partial text appears in the status line
          ("Listening: ...") and final chunks append to the transcript view
          one at a time (ACTION_FINAL broadcast per chunk).
- [ ] G2  Verdict + flags re-compute after EVERY chunk (live verdict view
          updates as more scam lines arrive), not only at call end.
- [ ] G3  INCREMENTAL SAVE — partial: the full transcript is memory-only
          and is DISCARDED at call end by design. What IS saved, and only
          at the FIRST scam verdict, is the report in SharedPreferences
          (`last_type=scam`, `last_report`, `last_flags`). Verify: end a
          scam call, reopen the app -> the saved scam report is shown.
          A safe call leaves NO saved transcript/report — record that.
- [ ] G4  Kill the app mid-call (swipe away) -> service behaviour + saved
          report state (record; no crash on next open).

## H. Model file presence on first run (no ENOENT)
- [ ] H1  Fresh install, no network tap: after setup completes, bundled
          models install themselves (`installBundled` from
          assets/models/vosk-model-{en,hi}.zip) — BUT the base APK has NO
          assets/ folder (download-models.sh was never run for this copy),
          so the bundled install FAILS with "Bundled model not available
          — use Download instead" and the app falls back to network
          download. Record: bundled-present (PASS) vs fallback (expected
          on this base). The APK must bundle the zips to pass H1.
- [ ] H2  With network: Download installs EN then HI (Auto), progress
          0–100%, then `isDownloaded` true. Verify all four required files
          exist per model: am/final.mdl, conf/model.conf, conf/mfcc.conf,
          graph/HCLG.fst (adb shell ls the app filesDir).
- [ ] H3  Interrupt a download (airplane mode mid-download) -> NO partial
          model folder left behind, Download button does NOT say "already
          downloaded", retry works (temp-folder + verify-all-files design).
- [ ] H4  Start listening with NO model installed -> no ENOENT crash;
          user is routed to Download / install instead.
- [ ] H5  Corrupt a model file (delete graph/HCLG.fst via adb) -> app
          treats the model as NOT downloaded and reinstalls, does not crash
          in Vosk Model() with ENOENT.

## I. UI glitches — rotation, small screen / low-end, dark theme
- [ ] I1  Rotate on every screen (landing, gate, main, live listening,
          demo verdict): no crash, no clipped text, no lost state beyond
          what the code tolerates (record any reset).
- [ ] I2  Small screen / low-end profile (e.g. 480x800, small font off,
          animator off): all buttons reachable by scrolling, no overlap of
          the starfield/hero with the demo card.
- [ ] I3  Dark theme: the app is dark by design (#050505 bg); confirm no
          light-theme flash on launch and no unreadable text.
- [ ] I4  Accessibility: font scaled to largest — verdict text, flags and
          buttons remain readable, nothing cut off.

## J. Low memory / robustness
- [ ] J1  Low-memory device (or `adb shell am send-trim-memory`): app does
          not crash during live listening; service keeps running (foreground
          service) or restarts cleanly.
- [ ] J2  Background the app during a demo / live listen -> return: state
          intact or cleanly reset, no crash.
- [ ] J3  Rapid taps (Start listening x3, demo buttons x2) -> no double
          service, no duplicated transcripts, no crash.
- [ ] J4  Airplane mode during live mic -> rule engine keeps working
          offline (Vosk on-device); only Gemma confirm is skipped.

## K. Recent calls + report loop
- [ ] K1  Recent calls list shows last 20 calls with name/number/type/time.
- [ ] K2  Report a number -> saved on-device; it shows REPORTED SCAM flag
          in recent calls on next open.
- [ ] K3  Incoming number is saved as last caller (RINGING) for the
          Report flow (needs READ_CALL_LOG on newer Android).
