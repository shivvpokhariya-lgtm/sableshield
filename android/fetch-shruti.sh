#!/bin/bash
# Re-fetch the pinned Shruti model + Cactus engine files, verifying every
# SHA-256 before replacing anything. Run when either needs an update.
#
#   ./fetch-shruti.sh
#
# Pinned versions:
#   Model:  Shruti Hindi, udgamlabs/Shruti, shruti.cact (29.5 MB)
#   Engine: Cactus 4.1.0, Cactus-Compute/cactus (Apache-2.0)
# After a version bump, update the matching constants in
# ModelDownloader.kt (MODEL_SIZE_BYTES, MODEL_SHA256) and the README.
set -euo pipefail
cd "$(dirname "$0")"

MODEL_URL="https://huggingface.co/udgamlabs/Shruti/resolve/main/shruti.cact"
MODEL_SHA256="b189e954aaed4a9fd41acbad3ac05e486381e96325b22a4c695b9ea5153d7065"
ENGINE_REV="main"
ENGINE_BASE="https://huggingface.co/Cactus-Compute/cactus/resolve/$ENGINE_REV/releases/4.1.0"
ARM64_SHA256="ba543bb4305f7648120b97f7be57e230fc5432a6eb7bc416817d1f2f78a1f5fb"
ARMV7_SHA256="2b0c1be04a662ba2f0d8dcb051c902924f9b4beaa187b6d2f5d39ab7c6ac5b30ba41"
HEADER_SHA256="9be7eb25b1d89180495d04a0d2c27053f282dac85add50cacc48d73302819d9d"

sha256() {
  if command -v sha256sum >/dev/null 2>&1; then sha256sum "$1" | cut -d' ' -f1
  else shasum -a 256 "$1" | cut -d' ' -f1; fi
}

# fetch URL DEST SHA256: download unless DEST already has the right hash.
fetch() {
  local url=$1 dest=$2 want=$3 got
  if [ -f "$dest" ] && [ "$(sha256 "$dest")" = "$want" ]; then
    echo "OK (already current): $dest"
    return 0
  fi
  echo "Downloading $url"
  mkdir -p "$(dirname "$dest")"
  curl -fL --retry 3 -o "$dest.part" "$url"
  got=$(sha256 "$dest.part")
  if [ "$got" != "$want" ]; then
    rm -f "$dest.part"
    echo "CHECKSUM MISMATCH for $url (got $got, expected $want) — file NOT replaced." >&2
    exit 1
  fi
  mv "$dest.part" "$dest"
  echo "OK: $dest"
}

fetch "$MODEL_URL" "app/src/main/assets/shruti.cact" "$MODEL_SHA256"
fetch "$ENGINE_BASE/android-arm64/libcactus.a" "app/src/main/cpp/prebuilt/arm64-v8a/libcactus.a" "$ARM64_SHA256"
fetch "$ENGINE_BASE/android-armv7/libcactus.a" "app/src/main/cpp/prebuilt/armeabi-v7a/libcactus.a" "$ARMV7_SHA256"
fetch "$ENGINE_BASE/android-arm64/cactus.h" "app/src/main/cpp/cactus.h" "$HEADER_SHA256"
ls -lh app/src/main/assets/shruti.cact app/src/main/cpp/prebuilt/*/libcactus.a app/src/main/cpp/cactus.h
echo "Done — rebuild the APK (Android Studio, or gradle assembleDebug)."
