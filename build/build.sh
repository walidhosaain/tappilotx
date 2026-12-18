#!/usr/bin/env bash
# Manual Android build pipeline: aapt2 -> javac -> d8 -> zipalign -> apksigner
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT="$PWD"
export JAVA_HOME="${JAVA_HOME:-$HOME/tools/jdk17}"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="${ANDROID_SDK:-$HOME/android-sdk}"
BT="$SDK/build-tools/35.0.0"
[ -x "$BT/d8" ] || BT="$SDK/build-tools/34.0.0"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
WORK="$ROOT/build/work"
rm -rf "$WORK"
mkdir -p "$WORK/res" "$WORK/classes" "$WORK/dex"

"$BT/aapt2" compile --dir app/src/main/res -o "$WORK/res.zip"
"$BT/aapt2" link -o "$WORK/unsigned.apk" -I "$ANDROID_JAR" \
  --manifest app/src/main/AndroidManifest.xml \
  --min-sdk-version 26 --target-sdk-version 34 \
  "$WORK/res.zip"

find app/src/main/java -name '*.java' > "$WORK/sources.txt"
LIBS=$(ls "$ROOT"/app/libs/*.jar | tr '\n' ':' | sed 's/:$//')
"$JAVA_HOME/bin/javac" -encoding UTF-8 -source 17 -target 17 -cp "$ANDROID_JAR:$LIBS" \
  -d "$WORK/classes" @"$WORK/sources.txt"

"$BT/d8" --lib "$ANDROID_JAR" --min-api 26 --output "$WORK/dex" \
  $(find "$WORK/classes" -name '*.class') "$ROOT"/app/libs/*.jar

cd "$WORK/dex" && zip -q ../unsigned.apk classes*.dex && cd "$ROOT"
# v3.26: merge META-INF/services from library jars (d8 drops them;
# coroutines MainDispatcherFactory is needed by Porter Dispatchers.Main)
mkdir -p "$WORK/services/META-INF/services"
for j in "$ROOT"/app/libs/*.jar; do
  (cd "$WORK/services" && unzip -oq "$j" 'META-INF/services/*' 2>/dev/null || true)
done
if [ -n "$(ls -A "$WORK/services/META-INF/services" 2>/dev/null)" ]; then
  (cd "$WORK/services" && zip -qr "$WORK/unsigned.apk" META-INF/services)
fi
# v3.19 native libs (Conscrypt + SPAKE2 for wireless ADB pairing)
if [ -d "$ROOT/app/src/main/jniLibs" ]; then
  (cd "$ROOT/app/src/main/jniLibs" && zip -qr "$WORK/unsigned.apk" . -x ".*" )
  # zip stores paths as arm64-v8a/... ; Android needs lib/<abi>/...
  python3 - "$WORK/unsigned.apk" <<'PYEOF'
import sys, zipfile, shutil, os
src=sys.argv[1]; tmp=src+".tmp"
zin=zipfile.ZipFile(src); zout=zipfile.ZipFile(tmp,"w",zipfile.ZIP_DEFLATED)
for item in zin.infolist():
    name=item.filename
    if name.endswith(".so") and not name.startswith("lib/"):
        name="lib/"+name
    zout.writestr(name, zin.read(item.filename))
zout.close(); zin.close(); shutil.move(tmp,src)
PYEOF
fi
"$BT/zipalign" -f 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"

# Signing: fresh keystore + password stay local in build/signer (gitignored).
# Password via PHONEAGENT_KEYSTORE_PASS env, else generated into local pass file.
SIGNER="$ROOT/build/signer"
mkdir -p "$SIGNER"
if [ ! -f "$SIGNER/phoneagent.keystore" ]; then
  PASS="${PHONEAGENT_KEYSTORE_PASS:-$(head -c 24 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 24)}"
  printf '%s' "$PASS" > "$SIGNER/pass.txt"
  chmod 600 "$SIGNER/pass.txt"
  "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$SIGNER/phoneagent.keystore" \
    -alias phoneagent -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$PASS" -keypass "$PASS" \
    -dname "CN=Walid Hossain, O=Phone Agent, C=BD" >/dev/null 2>&1
fi
PASS="${PHONEAGENT_KEYSTORE_PASS:-$(cat "$SIGNER/pass.txt")}"
"$BT/apksigner" sign --ks "$SIGNER/phoneagent.keystore" \
  --ks-pass "pass:$PASS" --key-pass "pass:$PASS" \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out "$ROOT/phone-agent.apk" "$WORK/aligned.apk"
# --min-sdk-version 21: apksigner skips v1 (JAR) verification at minSdk >= 24,
# so verify at 21 to prove v1+v2+v3 signatures are all present and valid.
"$BT/apksigner" verify --verbose --min-sdk-version 21 "$ROOT/phone-agent.apk"
"$BT/zipalign" -c -v 4 "$ROOT/phone-agent.apk" | tail -2
"$BT/aapt2" dump badging "$ROOT/phone-agent.apk"
ls -la "$ROOT/phone-agent.apk"
sha256sum "$ROOT/phone-agent.apk"
