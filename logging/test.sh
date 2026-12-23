#!/usr/bin/env bash
# JVM tests for the separated logging layer core (config/report/bundle).
# Env: JAVA_HOME (JDK17). No Android SDK needed for the pure core.
set -euo pipefail
cd "$(dirname "$0")"
: "${JAVA_HOME:?set JAVA_HOME (JDK17)}"
OUT=build/test-classes; mkdir -p "$OUT"
export JAVA_TOOL_OPTIONS="-Xmx512m"
"$JAVA_HOME/bin/javac" -encoding UTF-8 -d "$OUT" \
  ../src/com/jon/edroid/json/Json.java \
  src/com/jon/edroid/logging/*.java \
  tests/LoggingTestMain.java
"$JAVA_HOME/bin/java" -cp "$OUT" LoggingTestMain "$PWD/config.json"
