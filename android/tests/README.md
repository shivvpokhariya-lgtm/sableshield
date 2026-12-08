# SableShield Android — Test Harness (Agent D)

Base under test: copy of `~/workspace/sableshield-push/android` in
`~/workspace/sableshield-rebuild/buildtest/` (byte-identical to the base
at copy time; `diff -r` clean). Nothing in this `tests/` folder ships in
the app. `ScamEngineTest.kt` is a drop-in JVM unit test — it is NOT part
of the app source; see its header before adding it to a build.

## How to run

1. Build: `./tests/run_build.sh` (needs JDK 17 + Android SDK 35;
   see `ENVIRONMENT.md`). **2026-12-08 status: the build FAILS on this
   VM at dependency download (proxy resets Gradle's HTTPS; see
   `RESULTS.md` §2–§3) — the IPv4 daemon fix in `run_build.sh` is proven,
   the proxy reset is not. Mac/Android Studio is the working path.**
2. Engine checks (no phone, no build needed):
   `python3 tests/verify_engine.py`
3. APK checks (after a build): `./tests/check_apk.sh <path-to-apk>`
4. On-device checks: work through `TEST_CHECKLIST.md` on a real phone
   (emulator CANNOT test real calls — no cellular audio, no mic
   speakerphone path; demo buttons + UI checks do run on emulator).

## Known verdicts from the base code (verified 2026-12-08)

- Demo scam script → **90% SCAM RISK, 3 flags** (OTP + urgency/threat +
  do-not-tell). README's "94%" is stale — the code scores 90%.
- Demo safe script → **CURRENTLY 75% SCAM RISK, 2 flags (FAIL)**. The
  line "No, I do not need any OTP, password, or PIN" trips the OTP
  (+40) and password/PIN (+30) rules: matching is substring-based with
  no negation handling. README's "8% SAFE" does not match the code.
  Fix belongs to whoever owns ScamEngine/DemoScripts (Agents A–C):
  either reword the safe line ("No, I need nothing from you.") or add
  negation handling to the engine. Do NOT "fix" it by changing the
  expected value in this harness.
- No vibration anywhere in the base: `MicListenService` posts a
  high-priority heads-up notification on first scam flag, but never
  vibrates. If vibration is required, that is a feature gap, not a
  test failure of existing behaviour.
- Transcript is NOT persisted chunk-by-chunk: live transcript lives in
  memory (`transcriptBuffer` / `serviceTranscript`); only the scam
  report (`last_type`/`last_report`/`last_flags`) is saved to
  SharedPreferences at the FIRST scam verdict, so it survives the call
  ending. A safe call leaves no saved transcript at all.
