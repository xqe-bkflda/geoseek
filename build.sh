#!/bin/bash
# GeoSeek 构建脚本：aapt 打包资源 → javac 编译 → d8 转 dex → zipalign → apksigner 签名
set -e
cd "$(dirname "$0")"

# Android SDK 路径：优先用环境变量，回退到本机常见位置
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/usr/lib/android-sdk}}"
BT29="$SDK/build-tools/29.0.3"
BT36="$SDK/build-tools/36.0.0"
[ -d "$BT29" ] || BT29=$(ls -d "$SDK"/build-tools/29.* 2>/dev/null | head -1)
[ -d "$BT36" ] || BT36=$(ls -d "$SDK"/build-tools/36.* 2>/dev/null | head -1)
AJ="$SDK/platforms/android-23/android.jar"
[ -f "$AJ" ] || AJ=$(ls "$SDK"/platforms/android-*/android.jar 2>/dev/null | head -1)

# 签名密钥：本地没有就现生成一个玩具密钥（signing.store 不进 git）
KS="${KEYSTORE:-build/signing.store}"
KSPASS="${KEYPASS:-geoseek}"

# 清理：用新的时间戳目录，避免任何递归删除
STAMP=$(date +%s)
GEN=build/gen.$STAMP
CLS=build/classes.$STAMP
mkdir -p "$GEN" "$CLS"
"$BT29/aapt" package -f -m -J "$GEN" -M AndroidManifest.xml -S res -A assets -I "$AJ" -F build/base.apk
javac --release 17 -nowarn -encoding UTF-8 -cp "$AJ" -d "$CLS" "$GEN"/com/yg/geoseek/R.java src/com/yg/geoseek/*.java
"$BT36/d8" --min-api 23 --lib "$AJ" --output build $(find "$CLS" -name '*.class')
cp build/base.apk build/app.apk
(cd build && zip -q app.apk classes.dex)
"$BT29/zipalign" -f 4 build/app.apk build/aligned.apk
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -storepass "$KSPASS" -keypass "$KSPASS" -alias geoseek -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=GeoSeek,O=YG,C=CN" >/dev/null 2>&1
"$BT29/apksigner" sign --ks "$KS" --ks-pass "pass:$KSPASS" --key-pass "pass:$KSPASS" --out build/GeoSeek.apk build/aligned.apk
ls -la build/GeoSeek.apk
