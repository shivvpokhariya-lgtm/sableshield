# SableShield Android — Build/Test Results (Agent D, 2026-12-08)

Base: `~/workspace/sableshield-rebuild/buildtest/` — byte-identical copy of
`~/workspace/sableshield-push/android` (`diff -r` clean, 44 files).
No app code was edited. Nothing was committed or pushed.

## 1. Environment (full detail: tests/ENVIRONMENT.md)
- Started with: NO Java, NO Gradle, NO Android SDK, NO adb/emulator.
- Installed: OpenJDK 17.0.21.1 (apt); Gradle 8.9 (`~/gradle-dist/gradle-8.9`,
  same version as the wrapper); Android SDK `~/Android/Sdk` —
  cmdline-tools 11076708, platform-tools 37.0.3 (adb 1.0.41),
  platforms/android-35, build-tools 35.0.0; egress truststore
  `~/Android/egress-truststore.jks`; Gradle config
  `~/.gradle/gradle.properties` (proxy + truststore + `-Xmx1024m`,
  mode 600 — contains the VM egress proxy password from env).
- Gotchas found: Java `user.home` is `/root`, not `$HOME` — always export
  `GRADLE_USER_HOME=/home/hatch/.gradle`. `sdkmanager` cannot fetch its
  repository manifest through this proxy (Java ignores env proxy vars);
  SDK packages were downloaded directly with curl from URLs in
  `repository2-1.xml`. /tmp is a 512 MB tmpfs — SDK zips went to
  `buildtest/.sdk-downloads/` instead. No emulator installed, no device
  attached; real-call tests need a real phone in any case.

## 2. Base build: FAILED — two separate VM blockers, first one SOLVED
### Blocker 1 (solved): Gradle daemon IPC broken
Every `gradle` invocation failed with `A new daemon was started but could
not be connected to` / `The first result from the daemon was empty` — even
`gradle help` in /tmp. The daemon started and listened on 127.0.0.1, but
its log showed ZERO accepted connections from any Gradle client (a sibling
agent's daemons show the same). strace showed the client connecting via an
IPv4-mapped IPv6 address (`AF_INET6 ::ffff:127.0.0.1:port`).
FIX THAT WORKED: `-Djava.net.preferIPv4Stack=true` on client AND daemon
JVMs (in `GRADLE_OPTS` and in `~/.gradle/gradle.properties`
`org.gradle.jvmargs`). After that, `gradle help` → BUILD SUCCESSFUL in 8s.
This fix is now baked into `tests/run_build.sh` and the gradle.properties.

### Blocker 2 (UNSOLVED — stops the build): dependency downloads reset by the proxy
`assembleDebug` now runs, but fails resolving the AGP plugin:
```
Plugin [id: 'com.android.application', version: '8.7.3', apply: false]
was not found in any of the following sources: ... Plugin Repositories
(could not resolve plugin artifact
'com.android.application:com.android.application.gradle.plugin:8.7.3')
Searched in: Google, MavenRepo, Gradle Central Plugin Repository
BUILD FAILED in 12s
```
`--info` log (`tests/build-info.log`) shows the cause — the egress proxy
resets Gradle's HTTPS tunnels, repeatedly:
`I/O exception (java.net.SocketException) ... {tls}->http://hatch-egress-proxy:3128->https://dl.google.com:443: Connection reset`
(same for `repo.maven.apache.org`). curl fetches the same URLs fine
(e.g. the AGP 8.7.3 POM returns HTTP 200), so this is specific to
Gradle's Apache HttpClient through this proxy. Tried TLS 1.2 forcing
(`-Djdk.tls.client.protocols=TLSv1.2`) — no change. Module cache is empty
(`~/.gradle/caches/modules-2`, 20K). No pre-seeded dependency cache exists
anywhere on the VM.

## 3. APK status: NOT BUILT — why, and the exact next step
No APK exists. The build gets past daemon startup and fails only at
plugin/dependency download (Blocker 2). Next step, in order:
1. On THIS VM: fix or bypass the proxy reset for Gradle's HttpClient
   (e.g. pre-seed `~/.gradle/caches/modules-2` by downloading artifacts
   with curl into a local Maven repo, or build on a network without the
   intercepting proxy), then run `tests/run_build.sh` (it already carries
   the IPv4 fix). Expected output: `app/build/outputs/apk/debug/app-debug.apk`.
2. Fastest reliable path — Mac / Android Studio (the README-verified
   path): copy `~/workspace/sableshield-rebuild/buildtest/` to the Mac,
   open it in Android Studio, let Gradle sync finish (JDK 17+),
   create a launcher icon if prompted (manifest references
   `@mipmap/ic_launcher`), connect a phone, Run. Previously BUILD
   SUCCESSFUL on the Mac (Medium Phone API 37 emulator).
   NOTE: run `download-models.sh` first if bundled models are wanted —
   the base has NO `app/src/main/assets/` folder, so without it the APK
   has no bundled voice models (see H1 in the checklist).

## 4. Test harness files (all in buildtest/tests/)
- `README.md` — how to run everything + known verdicts.
- `ENVIRONMENT.md` — full environment findings + gotchas.
- `TEST_CHECKLIST.md` — on-device checklist A–K (install, setup flow,
  demos, API key, call auto-start, notification/vibration, transcript,
  models/ENOENT, rotation/small-screen/dark theme, low memory, calls+report).
- `verify_engine.py` — exact port of ScamEngine rules; runs with no
  phone and no build. RESULT: 6/7 pass, 1 real FAIL (see §5).
- `ScamEngineTest.kt` — drop-in JVM JUnit test (needs junit dep +
  working Gradle build; same expectations as verify_engine.py).
- `run_build.sh` — builds with the IPv4 fix, logs to tests/build-*.log.
- `check_apk.sh` — verifies a built APK (badging, size, version,
  bundled models, native libs).
- Build logs: `build-20261208.log`, `build-info.log`, `build-tls12.log`.

## 5. Test results per item
| # | Item | Result | Evidence |
|---|------|--------|----------|
| E1 | Base copy identical to source | PASS | `diff -r` clean, 44 files |
| E2 | JDK 17 / Gradle 8.9 / SDK 35 / adb installed | PASS | versions in §1 / ENVIRONMENT.md |
| E3 | Gradle daemon IPC | PASS (after fix) | `gradle help` BUILD SUCCESSFUL with preferIPv4Stack |
| E4 | `assembleDebug` (unchanged base) | FAIL (blocked) | AGP 8.7.3 unresolvable; proxy resets Gradle HTTPS (§2) |
| E5 | Demo SCAM script verdict | PASS (code-verified) | 90% SCAM RISK, 3 flags — matches 30 Oct record; README "94%" is stale |
| E6 | Demo SAFE script verdict | **FAIL — real defect** | Base scores **75% SCAM RISK, 2 flags**, not LOW RISK: the line "No, I do not need any OTP, password, or PIN" trips the OTP (+40) and password/PIN (+30) rules — substring matching, no negation handling. README "8% SAFE" does not match the code. Fix: reword the safe line or add negation handling (whoever owns ScamEngine/DemoScripts). |
| E7 | Hindi/Hinglish rules | PASS (code-verified) | Roman OTP + Hinglish urgency → 70%/2 flags; Hinglish urgency alone → 30%/1 flag; police threat → 25%/1 flag; benign/empty → safe |
| E8 | Notification + vibration | NOT RUN on device; code-checked: **no vibration exists** in the base (no Vibrator/setVibrate anywhere; only a high-priority heads-up notification on first scam flag). If vibration is required, it is a feature gap, not a test failure. |
| E9 | Transcript saved incrementally | NOT RUN on device; code-checked: PARTIAL by design — transcript is memory-only and discarded at call end; only the scam report (`last_type/last_report/last_flags`) is saved to SharedPreferences at the FIRST scam verdict. A safe call saves nothing. |
| E10 | Model presence / ENOENT | NOT RUN on device; code-checked: ModelDownloader enforces temp-folder + verify-all-4-files + atomic swap (2026-10-30 fix present); BUT the base APK has NO bundled models (`assets/` absent), so first-run install falls back to network download. |
| E11 | Call auto-start, rotation, low-memory, dark theme, small screen | NOT RUN — no APK, no device/emulator. Checklist items E, I, J ready in TEST_CHECKLIST.md. |
| E12 | APK produced | NOT BUILT — see §3. Never invent a link: there is none. |

## 6. Integration checklist for Agents A, B, C — STATUS: PENDING
Their results were NOT in my context when I finished, so NO merge was
attempted and the base above is the UNCHANGED base. Integration is still
pending. When their patches arrive:
### Merge order (least risky first)
1. **Agent A (call-start)** — CallStateReceiver / CallTrampolineActivity /
   MicListenService start path. Merge first: it is the most self-contained
   (receiver + trampoline), and everything else is tested through it.
2. **Agent B (listening / Vosk / model)** — MicListenService + ModelDownloader.
   Merge second: touches the same service file as A, so merge A first and
   resolve the service hunk-by-hunk.
3. **Agent C (engine / UI / verdict)** — ScamEngine / DemoScripts /
   MainActivity / layouts. Merge last: it changes user-visible verdicts,
   so verify it against §5 expectations (scam 90%/3 flags; safe LOW RISK)
   immediately after merging.
### Conflict risks to watch
- **MicListenService.kt** — likely touched by BOTH A (start/stop wiring)
  and B (listening/transcription loop). Expect overlapping hunks around
  `onFinalText`, `showScamWarning`, service lifecycle. Resolve by hand,
  keep both behaviours: A's start/stop + B's transcription.
- **MainActivity.kt** — likely touched by C (UI/verdict) and possibly B
  (model-download UI) and A (ACTION_START_LISTENING handling). Keep the
  permission gate + setup order intact; do not let a UI change drop the
  overlay-permission step (auto-start depends on it).
- **ScamEngine.kt / DemoScripts.kt** — if C (or anyone) "fixes" the safe
  demo, the fix MUST be in the engine or the script, never by editing the
  harness expectations. After merge, re-run `python3 tests/verify_engine.py`
  — it must show the safe demo as LOW RISK for the merge to be accepted.
  If A or B also touch the engine (unlikely), their changes must not
  change the scam demo from 90%/3 flags.
- **ModelDownloader.kt** — if B changes install/verify logic, re-check the
  4 required files (`am/final.mdl`, `conf/model.conf`, `conf/mfcc.conf`,
  `graph/HCLG.fst`) and the temp-folder + atomic-swap rules; a regression
  here reintroduces the 30 Oct ENOENT.
- **AndroidManifest.xml** — if A adds/changes the receiver, service, or
  permissions, diff the manifest hunk carefully: the foreground-service
  type (`microphone`), `USE_FULL_SCREEN_INTENT`, and the receiver's
  `PHONE_STATE` filter are all load-bearing for auto-start.
- **build.gradle.kts / version** — if anyone bumps AGP/Kotlin/compileSdk
  or adds a dependency, the VM build must be re-attempted (Blocker 2 may
  still block it; the Mac path is unaffected). Keep `versionName
  "0.1-prototype"` unless the merge deliberately bumps it, and record the
  new version in the APK check.
- **Do NOT merge into `~/workspace/sableshield-push/android`** (the
  pristine base) — merge only in `~/workspace/sableshield-rebuild/buildtest/`
  (or a fresh copy of it), and keep a `diff -r` against the base so the
  merge is reviewable.
### After merge, re-run in this order
1. `python3 tests/verify_engine.py` (must be 7/7 incl. safe demo).
2. `tests/run_build.sh` (needs Blocker 2 resolved, or the Mac path).
3. `tests/check_apk.sh <apk>`; confirm version + bundled models.
4. On a real phone, TEST_CHECKLIST.md items C1–C2, E1–E4, F1–F4, H1–H5
   first — they cover the three workstreams' riskiest behaviours.
