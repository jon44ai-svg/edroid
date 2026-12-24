#!/usr/bin/env bash
# JVM tests for the pure-Java core. Optional arg: path to a real F-Droid
# index-v2.json to parse (default /tmp/fd-index.json if present).
# Env: JAVA_HOME (JDK17), ANDROID_SDK (for android.jar, LogStore compile).
set -euo pipefail
cd "$(dirname "$0")"
: "${JAVA_HOME:?set JAVA_HOME (JDK17)}" "${ANDROID_SDK:?set ANDROID_SDK}"
AJ="$ANDROID_SDK/platforms/android-34/android.jar"
OUT=build/test-classes; mkdir -p "$OUT"
export JAVA_TOOL_OPTIONS="-Xmx512m"
"$JAVA_HOME/bin/javac" -encoding UTF-8 -cp "$AJ" -d "$OUT" \
  src/com/jon/edroid/json/Json.java \
  src/com/jon/edroid/model/*.java \
  src/com/jon/edroid/net/Http.java \
  src/com/jon/edroid/net/FdroidRepo.java \
  src/com/jon/edroid/net/GithubClient.java \
  src/com/jon/edroid/store/LogStore.java \
  src/com/jon/edroid/store/LogExport.java \
  src/com/jon/edroid/store/LogViewer.java \
  src/com/jon/edroid/store/BuildHistory.java \
  src/com/jon/edroid/store/PatchStore.java \
  src/com/jon/edroid/store/ZipStore.java \
  src/com/jon/edroid/termux/BuildScripts.java \
  src/com/jon/edroid/termux/InstallScripts.java \
  tests/TestMain.java
"$JAVA_HOME/bin/java" -cp "$OUT:$AJ" TestMain "${1:-/tmp/fd-index.json}"
