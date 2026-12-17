#!/bin/bash
# Build the final signed APK: Abtinz Persian Voice-to-Text v4.0
set -e
BT=/home/z/my-project/tools/android/build-tools/android-14
PLAT=/home/z/my-project/tools/android/platforms/android-34/android.jar
ECJ=/home/z/my-project/tools/jars/ecj.jar
cd /home/z/my-project/apk
rm -rf build && mkdir -p build/classes build/dex

echo "--- aapt2 compile"
$BT/aapt2 compile --dir res -o build/res.zip
echo "--- aapt2 link"
$BT/aapt2 link -o build/base.apk -I $PLAT --manifest AndroidManifest.xml -A assets build/res.zip --auto-add-overlay
echo "--- ecj compile"
java -jar $ECJ -nowarn -source 1.8 -target 1.8 -encoding UTF-8 -cp $PLAT -d build/classes src/com/fastudio/app/MainActivity.java
echo "--- d8 dex"
$BT/d8 --min-api 24 --lib $PLAT --output build/dex build/classes/com/fastudio/app/*.class
echo "--- package"
cd build && cp base.apk packed.apk && zip -q -j packed.apk dex/classes.dex
cd /home/z/my-project/apk
if [ -f jni/arm64-v8a/libfastudio.so ]; then zip -q build/packed.apk jni/arm64-v8a/libfastudio.so; fi
if [ -f jni/arm64-v8a/libtranscribe.so ]; then zip -q build/packed.apk jni/arm64-v8a/libtranscribe.so; fi
echo "--- align"
$BT/zipalign -f 4 build/packed.apk build/aligned.apk
echo "--- sign"
if [ ! -f /home/z/my-project/apk/fa.keystore ]; then
  keytool -genkeypair -keystore /home/z/my-project/apk/fa.keystore -alias fastudio -keyalg RSA -keysize 2048 -validity 10000 -storepass fastudio123 -keypass fastudio123 -dname "CN=Abtinz_art, OU=Mobile, O=Abtinz_art, L=Tehran, C=IR" 2>/dev/null
fi
$BT/apksigner sign --ks /home/z/my-project/apk/fa.keystore --ks-pass pass:fastudio123 --ks-key-alias fastudio --out /home/z/my-project/download/AbtinzPersianSTT-v4.0.apk build/aligned.apk
$BT/apksigner verify /home/z/my-project/download/AbtinzPersianSTT-v4.0.apk && echo APK_OK
ls -la /home/z/my-project/download/AbtinzPersianSTT-v4.0.apk