#!/usr/bin/env bash
# 免 Gradle 的构建脚本：aapt2 -> javac -> d8 -> zipalign -> apksigner
set -euo pipefail

BT=${BT:-/home/user/android/tools/bt/android-15}
ANDROID_JAR=${ANDROID_JAR:-/home/user/android/tools/pf/android-34-ext12/android.jar}
JDK_BIN=${JDK_BIN:-/home/user/android/tools/jdk/bin}
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BUILD="$ROOT/build"
GEN="$BUILD/gen"
CLASSES="$BUILD/classes"
DEX="$BUILD/dex"
OUT_APK="$ROOT/AutoClicker-2.2.0.apk"

for bin in "$BT/aapt2" "$BT/d8" "$BT/apksigner" "$BT/zipalign" "$ANDROID_JAR" "$JDK_BIN/javac" "$JDK_BIN/keytool"; do
  [ -e "$bin" ] || { echo "缺少构建组件: $bin"; exit 1; }
done

rm -rf "$GEN" "$CLASSES" "$DEX" "$BUILD"/*.apk "$BUILD/res.zip"
mkdir -p "$GEN" "$CLASSES" "$DEX"

echo "[1/6] 编译资源"
"$BT/aapt2" compile --dir "$ROOT/res" -o "$BUILD/res.zip"

echo "[2/6] 链接资源与清单"
"$BT/aapt2" link \
  -o "$BUILD/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$ROOT/AndroidManifest.xml" \
  --java "$GEN" \
  --min-sdk-version 24 \
  --target-sdk-version 33 \
  --version-code 24 \
  --version-name 2.2.0 \
  "$BUILD/res.zip"

echo "[3/6] 编译 Java 源码"
"$JDK_BIN/javac" -encoding UTF-8 --release 8 -nowarn \
  -classpath "$ANDROID_JAR" \
  -d "$CLASSES" \
  $(find "$ROOT/src" "$GEN" -name '*.java')

echo "[4/6] 生成 dex"
"$BT/d8" --release --min-api 24 --lib "$ANDROID_JAR" \
  --output "$DEX" \
  $(find "$CLASSES" -name '*.class')

echo "[5/6] 打包对齐"
cp "$BUILD/base.apk" "$BUILD/unsigned.apk"
( cd "$DEX" && zip -q -j -0 -X "$BUILD/unsigned.apk" classes.dex )
"$BT/zipalign" -f 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"

echo "[6/6] 签名"
KS="$BUILD/debug.keystore"
if [ ! -f "$KS" ]; then
  "$JDK_BIN/keytool" -genkeypair -keystore "$KS" -alias autoclicker \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass autoclicker -keypass autoclicker \
    -dname "CN=AutoClicker, O=Gugugu, C=CN"
fi
"$JDK_BIN/java" -jar "$BT/lib/apksigner.jar" sign \
  --ks "$KS" --ks-pass pass:autoclicker \
  --key-pass pass:autoclicker --ks-key-alias autoclicker \
  --min-sdk-version 24 \
  --out "$OUT_APK" "$BUILD/aligned.apk"

echo
echo "构建完成: $OUT_APK"
ls -lh "$OUT_APK"
