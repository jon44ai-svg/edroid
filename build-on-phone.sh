#!/data/data/com.termux/files/usr/bin/bash
# Rebuild eDroid inside Termux on the phone (no Gradle).
# Needs: openjdk-17, aapt2, python3  (pkg install openjdk-17 aapt2 python)
#        ~/android-sdk with build-tools + a platform (from the Grayjay build)
# Termux has no zipalign package and the SDK one is x86_64, so alignment
# uses the bundled tools/zipalign.py. d8/apksigner are shell+jar, they run.
set -euo pipefail
cd "$(dirname "$0")"

for t in java javac keytool aapt2 python3; do
  command -v "$t" >/dev/null 2>&1 || { echo "missing: $t  ->  pkg install openjdk-17 aapt2 python"; exit 1; }
done
SDK="${ANDROID_HOME:-$HOME/android-sdk}"
[ -d "$SDK/build-tools" ] || { echo "no Android SDK at $SDK (set ANDROID_HOME)"; exit 1; }
BT=$(ls -d "$SDK"/build-tools/*/ | sort -V | tail -1); BT="${BT%/}"
AJ=$(ls "$SDK"/platforms/*/android.jar | sort -V | tail -1)
echo "build-tools: $BT"
echo "android.jar: $AJ"
export JAVA_TOOL_OPTIONS="-Xmx512m"
OUT="$PWD/build"; mkdir -p "$OUT/classes"

aapt2 compile --dir res -o "$OUT/res.zip"
aapt2 link -o "$OUT/unsigned.apk" -I "$AJ" --manifest AndroidManifest.xml \
  "$OUT/res.zip" --min-sdk-version 29 --target-sdk-version 34
javac -encoding UTF-8 -source 8 -target 8 -classpath "$AJ" -d "$OUT/classes" \
  $(find src -name '*.java')
"$BT/d8" --lib "$AJ" --min-api 29 --output "$OUT" $(find "$OUT/classes" -name '*.class')
python3 - "$OUT/unsigned.apk" "$OUT/classes.dex" <<'PY'
import sys, zipfile
apk, dex = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk, 'a', zipfile.ZIP_DEFLATED) as z:
    z.write(dex, 'classes.dex')
PY
python3 tools/zipalign.py -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
KS="$OUT/debug.keystore"
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -storepass android \
  -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=Android Debug,O=Android,C=US"
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --out "$OUT/edroid.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify "$OUT/edroid.apk"
aapt2 dump permissions "$OUT/edroid.apk"
ls -lh "$OUT/edroid.apk"; sha256sum "$OUT/edroid.apk"
if [ -d "$HOME/storage/downloads" ]; then
  cp "$OUT/edroid.apk" "$HOME/storage/downloads/edroid.apk"
  echo "copied to ~/storage/downloads/edroid.apk — open it from Downloads to install"
fi
echo "BUILD OK"
