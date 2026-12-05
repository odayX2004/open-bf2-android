#!/usr/bin/env bash
# JVM tests of the touch layout model (android/app/src/test/.../TouchLayoutTest.java). TouchLayout.java is pure Java,
# so the host JDK compiles it with the test and no android.jar (which also proves it imports no android.*).
#   tools/test_touch_layout.sh      -> one line per case, "all N checks passed"; exit 1 on any failure
set -euo pipefail
cd "$(dirname "$0")/.."
P=io/github/sami16kazah/openbf2
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
java -m jdk.compiler/com.sun.tools.javac.Main -encoding UTF-8 -source 8 -target 8 -Xlint:-options -d "$OUT" \
    "android/app/src/main/java/$P/TouchLayout.java" "android/app/src/test/java/$P/TouchLayoutTest.java"
java -cp "$OUT" io.github.sami16kazah.openbf2.TouchLayoutTest
