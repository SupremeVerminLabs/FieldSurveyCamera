#!/usr/bin/env bash
# Offline verifier for the pure-Kotlin :core module.
# Uses the Kotlin compiler + JUnit jars bundled inside a Gradle distribution, so it works with
# no network and no Android SDK. This is NOT the normal build (use ./gradlew :core:test for that);
# it exists so the measurement logic can be compiled and tested anywhere a Gradle dist exists.
# Usage: tools/core-test.sh [TestClassFQN ...]   (default: every *Test.kt class)
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
GRADLE_LIB="${GRADLE_LIB:-$(ls -d /opt/gradle*/lib 2>/dev/null | head -1)}"
[ -d "$GRADLE_LIB" ] || { echo "Set GRADLE_LIB to a Gradle distribution lib dir"; exit 2; }
OUT="${OUT:-/tmp/fieldsurvey-core-build}"; rm -rf "$OUT"; mkdir -p "$OUT/main" "$OUT/test"
j() { ls "$GRADLE_LIB"/$1 | head -1; }
KC_CP="$(j 'kotlin-compiler-embeddable-*.jar'):$(j 'kotlin-stdlib-*.jar'):$(j 'kotlin-script-runtime-*.jar'):$(j 'kotlin-reflect-*.jar'):$(j 'trove4j-*.jar'):$(j 'annotations-*.jar'):$(j 'kotlin-daemon-embeddable-*.jar'):$(j 'kotlinx-coroutines-core-jvm-*.jar')"
LIB_CP="$(j 'kotlin-stdlib-*.jar'):$(j 'kotlinx-serialization-core-jvm-*.jar'):$(j 'kotlinx-serialization-json-jvm-*.jar')"
TEST_CP="$LIB_CP:$(j 'junit-4*.jar'):$(j 'hamcrest-core-*.jar')"
kc() { java -cp "$KC_CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -nowarn "$@"; }
echo "== compiling main"
MAIN_SRC="$(find "$ROOT/core/src/main" -name '*.kt')"
if [ -n "$MAIN_SRC" ]; then kc -cp "$LIB_CP" -d "$OUT/main" $MAIN_SRC; else echo "(no main sources yet)"; fi
echo "== compiling tests"; kc -cp "$TEST_CP:$OUT/main" -Xfriend-paths="$OUT/main" -d "$OUT/test" $(find "$ROOT/core/src/test" -name '*.kt')
if [ $# -gt 0 ]; then CLASSES="$*"; else
  CLASSES="$(cd "$ROOT/core/src/test/kotlin" && find . -name '*Test.kt' | sed 's|^\./||;s|\.kt$||;s|/|.|g' | tr '\n' ' ')"; fi
echo "== running: $CLASSES"
java -cp "$TEST_CP:$OUT/main:$OUT/test:$ROOT/core/src/test/resources" org.junit.runner.JUnitCore $CLASSES
