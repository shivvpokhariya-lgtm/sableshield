# SableShield Android — Environment findings (Agent D, 2026-12-08, Linux VM)

## What the VM had at start
- No Java, no Gradle, no Android SDK, no adb/emulator. `ANDROID_HOME` unset.
- OS: Ubuntu 24.04 (noble), x86_64, 4 vCPU, 7.8 GB RAM (~0.6–1.0 GB free
  under load — other agents share this VM), 118 GB disk free, /tmp is a
  512 MB tmpfs (fills fast — do NOT download SDK zips there).
- Network: egress via authenticated proxy `hatch-egress-proxy:3128`
  (credentials in env `https_proxy`); TLS interception with a custom CA
  (`/run/hatch/egress-tls/ca-bundle.pem`, `hatch-egress-ca.pem`).
  curl works; Java tools do NOT pick up proxy env vars or the custom CA.

## What Agent D installed (all under ~, reusable)
- JDK 17: `apt-get install openjdk-17-jdk-headless` → OpenJDK 17.0.21.1,
  `/usr/lib/jvm/java-17-openjdk-amd64`.
- Gradle 8.9: `/home/hatch/gradle-dist/gradle-8.9` (unzipped from the
  `gradle-8.9-bin.zip` already present in /tmp; same version as the
  project's wrapper, `gradle-8.9-bin.zip` per `gradle-wrapper.properties`).
- Android SDK: `/home/hatch/Android/Sdk`
  - `cmdline-tools/latest` (11076708) — its `sdkmanager` CANNOT fetch the
    remote repository manifest through this proxy (Java ignores env proxy
    vars; `IO exception while downloading manifest`, `Failed to find
    package`). Workaround used: direct curl downloads of the packages
    (URLs taken from `repository2-1.xml`).
  - `platform-tools` 37.0.3 — `adb version 1.0.41`.
  - `platforms/android-35` (platform-35_r02.zip, `android.jar` present).
  - `build-tools/35.0.0` (aapt2 2.19, d8 present).
  - `licenses/android-sdk-license` (standard hashes — sdkmanager had
    already accepted all licenses before its manifest fetch failed).
- Egress truststore for Java: `/home/hatch/Android/egress-truststore.jks`
  (hatch-egress CA imported, password `changeit`).
- Gradle config: `/home/hatch/.gradle/gradle.properties` (mode 600) —
  proxy host/port/user/pass (generated from env, not typed), truststore
  props, `-Xmx1024m`. NOTE: it contains the VM egress proxy password;
  that is the shared VM egress credential already present in env, not a
  user secret — but do not copy the file elsewhere.
- Gradle user home: Java's `user.home` is `/root`, NOT `$HOME`
  (`/home/hatch`). Always export `GRADLE_USER_HOME=/home/hatch/.gradle`
  or Gradle silently uses `/root/.gradle` and ignores the proxy config.

## Base build result: FAILED — Gradle daemon IPC broken on this VM
- `gradle assembleDebug` (and even `gradle help` in /tmp) fails every time:
  `A new daemon was started but could not be connected to` (normal mode)
  / `The first result from the daemon was empty` (`--no-daemon`).
- Evidence: the daemon DOES start, binds 127.0.0.1:port, writes
  `Daemon server started` + greeting, and stays alive ~10 s. But its log
  shows ZERO `Accepted connection` lines from any Gradle client
  (the only accepted connection in any log was Agent D's own Python
  probe, which the daemon answered and then discarded as garbage).
  A sibling agent's daemons (`/root/.gradle/daemon/8.9/daemon-13177`,
  `daemon-13434`, started 05:07) show the same 0 accepted connections —
  this is VM-wide, not specific to this project or to Agent D's config.
- Ruled out: proxy/truststore props (fresh empty GRADLE_USER_HOME fails
  identically); heap size (1024m and 2048m both fail); daemon vs
  `--no-daemon`; stdout-to-file redirect; loopback TCP itself (Python and
  a Java socket test both connect to 127.0.0.1 fine).
- strace of the client shows a single IPv6-mapped connect:
  `connect(..., AF_INET6 ::ffff:127.0.0.1:42085) = EINPROGRESS` — the
  client connects via an IPv4-mapped IPv6 address while the daemon
  listens on IPv4 127.0.0.1. Unproven as the cause, but the one remaining
  lead: retry with `-Djava.net.preferIPv4Stack=true` on both client and
  daemon JVMs.
- No emulator is installed (no `emulator` binary, no system images);
  no physical device is attached (`adb` finds nothing). Real-call tests
  need a real phone regardless — emulator cannot test calls.
- Consequence: NO APK could be built on this VM. See `tests/run_build.sh`
  for the exact command to retry, and `RESULTS.md` for the Mac /
  Android Studio fallback (the README-verified path: open the folder in
  Android Studio, Gradle sync, Run on a phone; previously BUILD
  SUCCESSFUL on the Mac with Medium Phone API 37 emulator).

## SDK packages downloaded (kept for retry)
`~/workspace/sableshield-rebuild/buildtest/.sdk-downloads/` —
platform-tools_r37.0.3-linux.zip, platform-35_r02.zip,
build-tools_r35_linux.zip. Safe to delete after a successful build.
