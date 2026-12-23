#!/usr/bin/env bash
# eDroid Logger build (R30 separated logging layer): aapt2 + javac + d8
# + zipalign + apksigner, no Gradle. Signs with the SAME keystore as
# eDroid manager (../build/debug.keystore) — required for the
# signature-permission log provider. Never generate a different key.
# Env: JAVA_HOME (JDK17), ANDROID_SDK (build-tools/34.0.0, platforms/android-34)
set -euo pipefail
cd "$(dirname "$0")"
: "${JAVA_HOME:?set JAVA_HOME (JDK17)}" "${ANDROID_SDK:?set ANDROID_SDK}"
BT="$ANDROID_SDK/build-tools/34.0.0"; AJ="$ANDROID_SDK/platforms/android-34/android.jar"
OUT="${OUT:-$PWD/build}"; mkdir -p "$OUT/classes"
export PATH="$JAVA_HOME/bin:$PATH"
export JAVA_TOOL_OPTIONS="-Xmx512m"
"$BT/aapt2" compile --dir res -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$AJ" --manifest AndroidManifest.xml \
  "$OUT/res.zip" --min-sdk-version 29 --target-sdk-version 34
"$JAVA_HOME/bin/javac" -encoding UTF-8 -source 8 -target 8 -classpath "$AJ" \
  -d "$OUT/classes" \
  ../src/com/jon/edroid/json/Json.java \
  $(find src -name '*.java')
"$BT/d8" --lib "$AJ" --min-api 29 --output "$OUT" $(find "$OUT/classes" -name '*.class')
cd "$OUT" && zip -q unsigned.apk classes.dex && cd "$OLDPWD"
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
KS="../build/debug.keystore"
[ -f "$KS" ] || { echo "missing $KS — Logger MUST share eDroid's signing key" >&2; exit 1; }
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android \
  --out "$OUT/edroid-logger.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify "$OUT/edroid-logger.apk"
"$BT/aapt2" dump badging "$OUT/edroid-logger.apk" | head -5
"$BT/aapt2" dump permissions "$OUT/edroid-logger.apk"
ls -lh "$OUT/edroid-logger.apk"; sha256sum "$OUT/edroid-logger.apk"
