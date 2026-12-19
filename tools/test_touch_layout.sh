#!/usr/bin/env bash
# JVM tests of the touch layout and graphics models. Both are pure Java and compile without android.jar.
#   tools/test_touch_layout.sh      -> all checks passed; exit 1 on any failure
set -euo pipefail
cd "$(dirname "$0")/.."
P=io/github/sami16kazah/openbf2
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
java -m jdk.compiler/com.sun.tools.javac.Main -encoding UTF-8 -source 8 -target 8 -Xlint:-options -d "$OUT" \
    "android/app/src/main/java/$P/TouchLayout.java" "android/app/src/main/java/$P/Graphics.java" \
    "android/app/src/test/java/$P/TouchLayoutTest.java" "android/app/src/test/java/$P/GraphicsTest.java"
java -cp "$OUT" io.github.sami16kazah.openbf2.TouchLayoutTest
java -cp "$OUT" io.github.sami16kazah.openbf2.GraphicsTest
