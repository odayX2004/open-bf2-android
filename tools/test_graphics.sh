#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
ANDROID_JAR="$SDK/platforms/android-35/android.jar"
if [ ! -f "$ANDROID_JAR" ]; then
    echo "Android 35 android.jar not found under ANDROID_HOME or ANDROID_SDK_ROOT" >&2
    exit 1
fi
P=io/github/sami16kazah/openbf2
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options -cp "$ANDROID_JAR" -d "$OUT" \
    "android/app/src/main/java/$P/Graphics.java" "android/app/src/test/java/$P/GraphicsTest.java"
java -cp "$OUT:$ANDROID_JAR" io.github.sami16kazah.openbf2.GraphicsTest
