#!/bin/bash
# Build the UNCHANGED base (or the merged tree) and report the result.
# Usage: ./tests/run_build.sh [assembleDebug|assembleRelease]
# Requires: JDK 17, Android SDK 35 (see tests/ENVIRONMENT.md).
# Exit 0 = APK produced; non-zero = build failed (see log).
set -u
cd "$(dirname "$0")/.."
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
export ANDROID_HOME=${ANDROID_HOME:-$HOME/Android/Sdk}
export ANDROID_SDK_ROOT=$ANDROID_HOME
export GRADLE_USER_HOME=${GRADLE_USER_HOME:-$HOME/.gradle}
# Java's user.home is /root, not $HOME: without GRADLE_USER_HOME Gradle
# silently uses /root/.gradle and ignores the proxy/truststore config.
TASK=${1:-assembleDebug}
LOG=tests/build-$(date +%Y%m%d-%H%M%S).log
echo "== SableShield build: $TASK (log: $LOG)"
echo "== JAVA_HOME=$JAVA_HOME ANDROID_HOME=$ANDROID_HOME GRADLE_USER_HOME=$GRADLE_USER_HOME"
# Prefer the wrapper (same Gradle 8.9 as the project pins); fall back to
# the standalone 8.9 distribution if the wrapper cannot download.
if [ -x ./gradlew ]; then
  ./gradlew "$TASK" --console=plain --stacktrace >"$LOG" 2>&1
else
  ~/gradle-dist/gradle-8.9/bin/gradle "$TASK" --console=plain --stacktrace >"$LOG" 2>&1
fi
RC=$?
if [ $RC -eq 0 ]; then
  echo "== BUILD SUCCESSFUL"
  ./tests/check_apk.sh app/build/outputs/apk/debug/app-debug.apk 2>/dev/null || true
else
  echo "== BUILD FAILED (exit $RC) — last 30 lines of $LOG:"
  tail -30 "$LOG"
fi
exit $RC
