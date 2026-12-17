#!/bin/bash
# TS Proxy build without Gradle: aapt2 + javac + d8 + zipalign + apksigner.
#
# Environment:
#   JAVA_HOME          JDK 17+ (default: java on PATH)
#   ANDROID_SDK_ROOT   Android SDK with build-tools and platforms/android-36
#   OUT                output APK path (default: ./TSProxy.apk)
#   SIGN=0             produce an unsigned APK (CI without signing secrets)
#   KEYSTORE           signing keystore (default: ~/.tsproxy/tsproxy-release.keystore,
#                      created on first local build; never commit it)
#   KEYSTORE_PASS_FILE file with store+key password, one per line (apksigner format)
set -euo pipefail
APP="$(cd "$(dirname "$0")" && pwd)"
WORK="$APP/work"
OUT="${OUT:-$APP/TSProxy.apk}"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/android-sdk}}"
if [ -n "${JAVA_HOME:-}" ]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
# newest build-tools
BT="$(ls -d "$SDK"/build-tools/*/ | sort -V | tail -1)"
BT="${BT%/}"
PLATFORM="$SDK/platforms/android-36/android.jar"
[ -f "$PLATFORM" ] || PLATFORM="$(ls "$SDK"/platforms/*/android.jar | sort -V | tail -1)"
echo "build-tools: $BT"
echo "platform:    $PLATFORM"

if [ ! -f "$APP/jniLibs/arm64-v8a/libtailscaled.so" ]; then
  "$APP/fetch-tailscale.sh"
fi
"$APP/fetch-jsch.sh"

mkdir -p "$APP/assets"
rm -rf "$WORK"; mkdir -p "$WORK/classes" "$WORK/dex" "$WORK/res" "$WORK/gen" "$(dirname "$OUT")"
"$BT/aapt2" compile --dir "$APP/res" -o "$WORK/res/res.zip"
"$BT/aapt2" link -o "$WORK/app-unsigned.apk" -I "$PLATFORM" \
  --manifest "$APP/AndroidManifest.xml" -A "$APP/assets" \
  --java "$WORK/gen" \
  --min-sdk-version 26 --target-sdk-version 36 "$WORK/res/res.zip"
javac -source 8 -target 8 -encoding US-ASCII -nowarn -cp "$PLATFORM:$APP/libs/jsch.jar" \
  -d "$WORK/classes" $(find "$APP/src" "$WORK/gen" -name "*.java")
"$BT/d8" --lib "$PLATFORM" --min-api 26 --output "$WORK/dex" $(find "$WORK/classes" -name "*.class") "$APP/libs/jsch.jar"
cp "$WORK/app-unsigned.apk" "$WORK/app.apk"
(cd "$WORK/dex" && zip -q "$WORK/app.apk" classes.dex)
# native libs stored uncompressed so extractNativeLibs extracts executable files
mkdir -p "$WORK/lib/arm64-v8a"
cp "$APP/jniLibs/arm64-v8a/libtailscaled.so" "$APP/jniLibs/arm64-v8a/libtailscale-cli.so" "$WORK/lib/arm64-v8a/"
(cd "$WORK" && zip -q -0 "$WORK/app.apk" lib/arm64-v8a/libtailscaled.so lib/arm64-v8a/libtailscale-cli.so)
"$BT/zipalign" -f 4 "$WORK/app.apk" "$WORK/app-aligned.apk"

if [ "${SIGN:-1}" = "0" ]; then
  cp "$WORK/app-aligned.apk" "$OUT"
  echo "UNSIGNED APK: $OUT"
else
  KS="${KEYSTORE:-$HOME/.tsproxy/tsproxy-release.keystore}"
  KSPASS_FILE="${KEYSTORE_PASS_FILE:-$KS.pass}"
  mkdir -p "$(dirname "$KS")"
  if [ ! -f "$KSPASS_FILE" ]; then
    python3 -c "import secrets,sys; p=secrets.token_urlsafe(24); open(sys.argv[1],'w').write(p+'\n'+p+'\n')" "$KSPASS_FILE"
    chmod 600 "$KSPASS_FILE"; echo "keystore password file created: $KSPASS_FILE"
  fi
  KSPASS="$(head -n 1 "$KSPASS_FILE")"
  if [ ! -f "$KS" ]; then
    keytool -genkeypair -keystore "$KS" -alias tsproxy -keyalg RSA -keysize 2048 \
      -validity 10950 -storepass "$KSPASS" -keypass "$KSPASS" \
      -dname "CN=TS Proxy, OU=Proxy, O=TS Proxy, C=ID" 2>/dev/null
    echo "keystore created: $KS"
  fi
  "$BT/apksigner" sign --ks "$KS" --ks-pass "file:$KSPASS_FILE" --key-pass "file:$KSPASS_FILE" \
    --out "$WORK/app-signed.apk" "$WORK/app-aligned.apk"
  "$BT/apksigner" verify --print-certs "$WORK/app-signed.apk"
  cp "$WORK/app-signed.apk" "$OUT"
fi
ls -lh "$OUT"
echo BUILD_SUCCESS
