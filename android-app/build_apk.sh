#!/usr/bin/env bash
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
BUILD_TOOLS="$SDK/build-tools/36.0.0"
PLATFORM="$SDK/platforms/android-36/android.jar"

if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ]; then
  JAVAC="$JAVA_HOME/bin/javac"
elif command -v javac >/dev/null 2>&1; then
  JAVAC="$(command -v javac)"
else
  echo "Error: javac not found. Set JAVA_HOME to a JDK 17+ installation." >&2
  exit 1
fi

APK_NAME="${APK_NAME:-GlassTube.apk}"

if [ -n "${KEYSTORE:-}" ]; then
  if [ -z "${KEYSTORE_PASS:-}" ]; then
    echo "Error: KEYSTORE_PASS must be set when using a custom KEYSTORE." >&2
    exit 1
  fi
  KS_FILE="$KEYSTORE"
  export KEYSTORE_PASS
  export KEY_PASS="${KEY_PASS:-$KEYSTORE_PASS}"
else
  KS_FILE="$HOME/.android/debug.keystore"
  export KEYSTORE_PASS="android"
  export KEY_PASS="android"
fi

OUT="$DIR/build"
rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/gen"

"$BUILD_TOOLS/aapt2" compile --dir "$DIR/app/src/main/res" -o "$OUT/res.zip"

"$BUILD_TOOLS/aapt2" link \
  -o "$OUT/unsigned.apk" \
  --manifest "$DIR/app/src/main/AndroidManifest.xml" \
  -I "$PLATFORM" \
  --java "$OUT/gen" \
  --min-sdk-version 26 \
  --target-sdk-version 36 \
  --version-code 9 \
  --version-name 0.9.0.0 \
  -R "$OUT/res.zip" \
  --auto-add-overlay

find "$DIR/app/src/main/java" "$OUT/gen" -name "*.java" > "$OUT/sources.txt"
"$JAVAC" -source 1.8 -target 1.8 -bootclasspath "$PLATFORM:$BUILD_TOOLS/core-lambda-stubs.jar" -d "$OUT/classes" @"$OUT/sources.txt"

"$BUILD_TOOLS/d8" --min-api 26 --lib "$PLATFORM" --output "$OUT/dex" $(find "$OUT/classes" -name "*.class")

cp "$OUT/unsigned.apk" "$OUT/with_dex.apk"
(cd "$OUT/dex" && zip -q -r "$OUT/with_dex.apk" classes.dex)

"$BUILD_TOOLS/zipalign" -f 4 "$OUT/with_dex.apk" "$OUT/aligned.apk"

SIGN_ARGS=(
  sign
  --ks "$KS_FILE"
  --ks-pass env:KEYSTORE_PASS
  --key-pass env:KEY_PASS
  --out "$OUT/$APK_NAME"
)
if [ -n "${KEY_ALIAS:-}" ]; then
  SIGN_ARGS+=(--ks-key-alias "$KEY_ALIAS")
fi
SIGN_ARGS+=("$OUT/aligned.apk")

"$BUILD_TOOLS/apksigner" "${SIGN_ARGS[@]}"

"$BUILD_TOOLS/apksigner" verify --verbose "$OUT/$APK_NAME" | head -n 8
ls -lh "$OUT/$APK_NAME"
sha256sum "$OUT/$APK_NAME"
