#!/bin/bash
# 流光（HaloX）命令行构建脚本：aapt2 → javac → d8 → zipalign → apksigner
# 依赖：JDK 17、Android SDK（platforms/android-34 + build-tools/34.0.0）、python3（可选，仅缺失图标时生成）
# 环境变量可覆盖默认路径：ANDROID_SDK / JDK_HOME（或 JAVA_HOME）/ OUT_APK
set -euo pipefail

PROJ_DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$PROJ_DIR"

SDK="${ANDROID_SDK:-/home/user/tools/android-sdk}"
BT="$SDK/build-tools/34.0.0"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
JDK="${JDK_HOME:-${JAVA_HOME:-/home/user/tools/jdk17}}"

AAPT2="$BT/aapt2"
D8="$BT/d8"
ZIPALIGN="$BT/zipalign"
APKSIGNER="$BT/apksigner"
JAVAC="$JDK/bin/javac"

BUILD="$PROJ_DIR/build"
mkdir -p "$BUILD"

# 图标：仓库不含二进制 PNG。若缺失则用 scripts/make_icon.py 程序化生成（需 python3 + Pillow）
if [ ! -f app/src/main/res/mipmap-xxxhdpi/ic_launcher.png ]; then
  if command -v python3 >/dev/null 2>&1; then
    python3 scripts/make_icon.py
  else
    echo "缺少图标 PNG：请安装 python3+Pillow 运行 scripts/make_icon.py，或自行放置 mipmap-*/ic_launcher.png" >&2
    exit 1
  fi
fi

# 签名密钥：仓库不含任何密钥。首次构建自动生成开发者自己的密钥（覆盖安装官方包需官方密钥）
if [ ! -f "$BUILD/halox.keystore" ]; then
  "$JDK/bin/keytool" -genkeypair \
    -keystore "$BUILD/halox.keystore" -alias halox \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass android -keypass android \
    -dname "CN=HaloX Open Source, OU=Dev, O=HaloX, L=City, ST=State, C=CN"
fi

rm -rf "$BUILD/classes" "$BUILD/dex" "$BUILD/gen" "$BUILD/res.zip" "$BUILD/unsigned.apk" "$BUILD/unsigned_base.apk" "$BUILD/aligned.apk" "$BUILD/HaloX-signed.apk" "$BUILD/HaloX-signed.apk.idsig"
mkdir -p "$BUILD/classes" "$BUILD/dex" "$BUILD/gen"

echo "[1/6] aapt2 compile"
"$AAPT2" compile --dir app/src/main/res -o "$BUILD/res.zip"

echo "[2/6] aapt2 link"
"$AAPT2" link \
  -o "$BUILD/unsigned_base.apk" \
  -I "$ANDROID_JAR" \
  --manifest app/src/main/AndroidManifest.xml \
  --java "$BUILD/gen" \
  --min-sdk-version 28 \
  --target-sdk-version 34 \
  --version-code 21 \
  --version-name "1.1" \
  "$BUILD/res.zip"

echo "[3/6] javac"
find app/src/main/java "$BUILD/gen" -name "*.java" > "$BUILD/sources.txt"
"$JAVAC" -source 8 -target 8 -encoding UTF-8 \
  -bootclasspath "$ANDROID_JAR" \
  -classpath "$ANDROID_JAR" \
  -d "$BUILD/classes" \
  @"$BUILD/sources.txt"

echo "[4/6] d8"
find "$BUILD/classes" -name "*.class" > "$BUILD/classes_list.txt"
"$D8" --lib "$ANDROID_JAR" --min-api 28 --output "$BUILD/dex" @"$BUILD/classes_list.txt"

cp "$BUILD/unsigned_base.apk" "$BUILD/unsigned.apk"
(cd "$BUILD/dex" && zip -q -X "$BUILD/unsigned.apk" classes.dex)

echo "[5/6] zipalign"
"$ZIPALIGN" -f -p 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"

echo "[6/6] apksigner"
"$APKSIGNER" sign \
  --ks "$BUILD/halox.keystore" \
  --ks-key-alias halox \
  --ks-pass pass:android \
  --key-pass pass:android \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --v3-signing-enabled false \
  --out "$BUILD/HaloX-signed.apk" \
  "$BUILD/aligned.apk"

"$APKSIGNER" verify --verbose --print-certs "$BUILD/HaloX-signed.apk"

OUT_APK="${OUT_APK:-$PROJ_DIR/../环光X.apk}"
cp -f "$BUILD/HaloX-signed.apk" "$OUT_APK"
echo "Copied to: $OUT_APK"
ls -la "$OUT_APK"
