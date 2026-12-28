#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "$0")" && pwd)"
APP_DIR="$PROJECT_DIR/app"
SRC_DIR="$APP_DIR/src/main"
BUILD_DIR="$PROJECT_DIR/build/direct"
DIST_DIR="$PROJECT_DIR/dist"

# Auto-detect portable toolchain or standard ANDROID_HOME / JAVA_HOME
TOOLCHAIN="${TOOLCHAIN:-$HOME/.local/android-toolchain}"
if [[ -z "${JAVA_HOME:-}" && -d "$TOOLCHAIN/jdk" ]]; then
    export JAVA_HOME="$TOOLCHAIN/jdk"
fi
export PATH="${JAVA_HOME:+$JAVA_HOME/bin:}$PATH"

ANDROID_SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$TOOLCHAIN/android-sdk}}"
ANDROID_JAR="${ANDROID_JAR:-$ANDROID_SDK/platforms/android-35/android.jar}"
D8_JAR="${D8_JAR:-$ANDROID_SDK/build-tools/35.0.0/lib/d8.jar}"
APKSIGNER_JAR="${APKSIGNER_JAR:-$ANDROID_SDK/build-tools/35.0.0/lib/apksigner.jar}"

if [[ -x "$TOOLCHAIN/sdk-arm64/build-tools/aapt2" ]]; then
    AAPT2="$TOOLCHAIN/sdk-arm64/build-tools/aapt2"
    ZIPALIGN="$TOOLCHAIN/sdk-arm64/build-tools/zipalign"
else
    AAPT2="${AAPT2:-$ANDROID_SDK/build-tools/35.0.0/aapt2}"
    ZIPALIGN="${ZIPALIGN:-$ANDROID_SDK/build-tools/35.0.0/zipalign}"
fi

KEYSTORE="${KEYSTORE:-$PROJECT_DIR/chatgptweb-release.keystore}"
KEY_ALIAS="${KEY_ALIAS:-chatgptweb}"
KEY_PASS="${KEY_PASS:-chatgptweb2026}"
APK_NAME="${APK_NAME:-ChatGPT-WebView-v1.0.2.apk}"

echo "==> Checking toolchain..."
for tool in "$AAPT2" "$ZIPALIGN"; do
    [[ -x "$tool" ]] || { echo "Missing executable: $tool" >&2; exit 1; }
done
for jar in "$ANDROID_JAR" "$D8_JAR" "$APKSIGNER_JAR"; do
    [[ -f "$jar" ]] || { echo "Missing jar: $jar" >&2; exit 1; }
done

rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/res_compiled" "$BUILD_DIR/gen" "$BUILD_DIR/classes" "$BUILD_DIR/dex" "$DIST_DIR"

echo "==> [1/5] Compiling resources with aapt2..."
"$AAPT2" compile --dir "$SRC_DIR/res" -o "$BUILD_DIR/res.zip"

echo "==> [2/5] Linking resources & generating R.java..."
"$AAPT2" link \
    -I "$ANDROID_JAR" \
    --manifest "$SRC_DIR/AndroidManifest.xml" \
    --java "$BUILD_DIR/gen" \
    --min-sdk-version 24 \
    --target-sdk-version 35 \
    --version-code 3 \
    --version-name "1.0.2" \
    --auto-add-overlay \
    -o "$BUILD_DIR/unsigned-unaligned.apk" \
    "$BUILD_DIR/res.zip"

echo "==> [3/5] Compiling Java sources (JDK 17 -> Java 11 bytecode)..."
mapfile -t JAVA_FILES < <(find "$SRC_DIR/java" "$BUILD_DIR/gen" -name '*.java')
javac --release 11 \
    -encoding UTF-8 \
    -classpath "$ANDROID_JAR" \
    -d "$BUILD_DIR/classes" \
    "${JAVA_FILES[@]}"

echo "==> [4/5] Dexing bytecode with d8..."
mapfile -t CLASS_FILES < <(find "$BUILD_DIR/classes" -name '*.class')
java -cp "$D8_JAR" com.android.tools.r8.D8 \
    --release \
    --min-api 24 \
    --lib "$ANDROID_JAR" \
    --output "$BUILD_DIR/dex" \
    "${CLASS_FILES[@]}"

echo "==> [5/5] Packaging, zipaligning, and signing APK (v1 + v2 + v3)..."
(cd "$BUILD_DIR/dex" && zip -q -u "$BUILD_DIR/unsigned-unaligned.apk" classes.dex)
"$ZIPALIGN" -f -p 4 "$BUILD_DIR/unsigned-unaligned.apk" "$BUILD_DIR/unsigned-aligned.apk"

if [[ ! -f "$KEYSTORE" ]]; then
    echo "==> Generating local signing keystore: $KEYSTORE"
    keytool -genkeypair -v \
        -keystore "$KEYSTORE" \
        -storetype PKCS12 \
        -alias "$KEY_ALIAS" \
        -keyalg RSA \
        -keysize 2048 \
        -validity 10000 \
        -storepass "$KEY_PASS" \
        -keypass "$KEY_PASS" \
        -dname "CN=ChatGPTWeb, OU=Personal, O=Local, L=Local, ST=Local, C=CN" >/dev/null 2>&1
fi

java -jar "$APKSIGNER_JAR" sign \
    --ks "$KEYSTORE" \
    --ks-key-alias "$KEY_ALIAS" \
    --ks-pass "pass:$KEY_PASS" \
    --key-pass "pass:$KEY_PASS" \
    --v1-signing-enabled true \
    --v2-signing-enabled true \
    --v3-signing-enabled true \
    --out "$DIST_DIR/$APK_NAME" \
    "$BUILD_DIR/unsigned-aligned.apk"

echo "==> Verifying APK signature..."
java -jar "$APKSIGNER_JAR" verify --verbose --print-certs "$DIST_DIR/$APK_NAME"

echo "==> Build succeeded: $DIST_DIR/$APK_NAME ($(du -h "$DIST_DIR/$APK_NAME" | awk '{print $1}'))"
