#!/bin/bash
# Runs the JVM unit tests of the "Check connection" module (org.telegram.zastogram.pathtest) without Gradle:
# the module's pure-logic classes have no Android dependency, so javac + JUnit 4 is enough and takes seconds
# (the Gradle unit-test task would compile the whole 3000-file app first).
# JUnit: JUNIT_JAR / HAMCREST_JAR, or the copies shipped inside the Gradle distribution.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
SRC=$HERE/../TMessagesProj/src
find_jar() { find "$HOME/.gradle/wrapper/dists" -name "$1" 2>/dev/null | head -1; }
JUNIT=${JUNIT_JAR:-$(find_jar 'junit-4*.jar')}
HAMCREST=${HAMCREST_JAR:-$(find_jar 'hamcrest-core-*.jar')}
[ -n "$JUNIT" ] && [ -n "$HAMCREST" ] || { echo "junit/hamcrest jars not found: set JUNIT_JAR and HAMCREST_JAR" >&2; exit 2; }
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
MAIN=$(ls "$SRC"/main/java/org/telegram/zastogram/pathtest/PathTest{Ids,Attempt,Verdict,Report,NativeResult}.java)
TESTS=$(ls "$SRC"/test/java/org/telegram/zastogram/pathtest/*Test.java)
javac -source 8 -target 8 -Xlint:-options -d "$OUT" -cp "$JUNIT:$HAMCREST" $MAIN $TESTS
CLASSES=$(cd "$SRC/test/java" && ls org/telegram/zastogram/pathtest/*Test.java | sed 's#/#.#g; s#\.java$##' | tr '\n' ' ')
java -cp "$OUT:$JUNIT:$HAMCREST" org.junit.runner.JUnitCore $CLASSES
