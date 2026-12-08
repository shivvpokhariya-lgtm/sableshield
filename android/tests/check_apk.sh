#!/bin/bash
# Verify a built APK: identity, size, version, bundled models.
# Usage: ./tests/check_apk.sh <path-to-apk>
set -u
APK=${1:?usage: check_apk.sh <apk>}
SDK=${ANDROID_HOME:-$HOME/Android/Sdk}
AAPT=$SDK/build-tools/35.0.0/aapt2
[ -f "$APK" ] || { echo "FAIL: no APK at $APK"; exit 1; }
echo "path: $APK"
echo "size: $(stat -c%s "$APK") bytes ($(du -h "$APK" | cut -f1))"
[ -x "$AAPT" ] || { echo "SKIP: aapt2 not found at $AAPT"; exit 0; }
"$AAPT" dump badging "$APK" 2>/dev/null | grep -E "package:|application-label|launchable-activity" || echo "WARN: aapt2 badging failed"
echo "--- bundled voice models (assets/models/) ---"
unzip -l "$APK" 2>/dev/null | grep -E "assets/models|lib/.*vosk|lib/.*jna" || echo "NONE: no bundled model zips and/or no Vosk native libs in APK"
echo "--- dex / native libs ---"
unzip -l "$APK" 2>/dev/null | grep -cE "\.dex$" | xargs echo "dex files:"
unzip -l "$APK" 2>/dev/null | grep -E "lib/arm64|lib/armeabi" | head -8
