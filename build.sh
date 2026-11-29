#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
BUILD_TOOLS="${BUILD_TOOLS:-/usr/lib/android-sdk/build-tools/29.0.3}"
ANDROID_JAR="${ANDROID_JAR:-/usr/lib/android-sdk/platforms/android-23/android.jar}"
AAPT="$BUILD_TOOLS/aapt"
DX="$BUILD_TOOLS/dx"
ZIPALIGN="$BUILD_TOOLS/zipalign"
APKSIGNER="$BUILD_TOOLS/apksigner"

OUT="$ROOT/build"
DIST="$ROOT/dist"
KEYSTORE="${KEYSTORE:-$ROOT/keystore.jks}"
KS_ALIAS="${KS_ALIAS:-bilihd}"
KS_PASS="${KS_PASS:-bilihd-dev}"

for tool in "$AAPT" "$DX" "$ZIPALIGN" "$APKSIGNER" "$ANDROID_JAR"; do
  [ -e "$tool" ] || { echo "missing: $tool" >&2; exit 1; }
done

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/stubs" "$DIST"

echo "[1/6] compile Xposed API stubs"
javac -source 8 -target 8 -bootclasspath "$ANDROID_JAR" \
  -d "$OUT/stubs" $(find "$ROOT/stubs" -name '*.java')

echo "[2/6] compile module"
javac -source 8 -target 8 -bootclasspath "$ANDROID_JAR" \
  -cp "$OUT/stubs" -d "$OUT/classes" $(find "$ROOT/src" -name '*.java')

echo "[3/6] dex"
"$DX" --dex --output="$OUT/classes.dex" "$OUT/classes"

echo "[4/6] package"
"$AAPT" package -f -M "$ROOT/AndroidManifest.xml" -A "$ROOT/assets" \
  -I "$ANDROID_JAR" -F "$OUT/base.apk"
rm -rf "$OUT/META-INF"
cp -r "$ROOT/META-INF" "$OUT/"
(cd "$OUT" && "$AAPT" add base.apk classes.dex \
  META-INF/xposed/module.prop META-INF/xposed/scope.list \
  META-INF/xposed/java_init.list >/dev/null)

echo "[5/6] align + sign"
"$ZIPALIGN" -f 4 "$OUT/base.apk" "$OUT/aligned.apk"
if [ ! -f "$KEYSTORE" ]; then
  echo "  generating local dev keystore: $KEYSTORE"
  keytool -genkeypair -keystore "$KEYSTORE" -alias "$KS_ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$KS_PASS" -keypass "$KS_PASS" \
    -dname "CN=BiliHD Portrait, OU=Dev, O=OpenSource, C=CN" >/dev/null 2>&1
fi
"$APKSIGNER" sign --ks "$KEYSTORE" --ks-key-alias "$KS_ALIAS" \
  --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --out "$DIST/bilihd-portrait.apk" "$OUT/aligned.apk"

echo "[6/6] done"
echo "APK: $DIST/bilihd-portrait.apk"
