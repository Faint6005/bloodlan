#!/usr/bin/env sh
set -eu
if [ -z "${ANDROID_NDK_HOME:-}" ]; then
  echo "Set ANDROID_NDK_HOME to your Android NDK directory (API 28+)." >&2
  exit 1
fi
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/android/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$OUT"
cd "$ROOT"
blood build --target android-arm64 --emit cdylib -o "$OUT/libbloodlan.so"
echo "Built $OUT/libbloodlan.so"
