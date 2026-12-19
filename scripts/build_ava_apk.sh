#!/usr/bin/env bash
# Build the signed AVA.ai APK (repo-relative paths; same pipeline as local build)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
T="$ROOT/tools"
P="$ROOT"
B="$T/build-tools-35"
J="$T/jdk21/bin"
OUT="$ROOT/out"

echo "== 0) restore text-stored assets (b64/parts) =="
python3 "$ROOT/scripts/decode_assets.py" "$ROOT"

echo "== 0b) ensure binary assets (release pack / fonts / placeholders) =="
bash "$ROOT/scripts/fetch_assets.sh"

rm -rf "$OUT"
mkdir -p "$OUT/flat" "$OUT/gen" "$OUT/classes"

echo "== 1) aapt2 compile resources =="
"$B/aapt2" compile --dir "$P/res" -o "$OUT/flat"

echo "== 2) aapt2 link =="
"$B/aapt2" link -o "$OUT/base.apk" \
  -I "$T/platforms/android-35/android.jar" \
  --manifest "$P/AndroidManifest.xml" \
  -A "$P/assets" \
  --java "$OUT/gen" \
  --auto-add-overlay \
  "$OUT/flat"/*.flat

echo "== 3) javac =="
find "$P/src" "$OUT/gen" -name "*.java" > "$OUT/sources.txt"
"$J/javac" --release 11 \
  -classpath "$T/platforms/android-35/android.jar" \
  -d "$OUT/classes" \
  @"$OUT/sources.txt"

echo "== 4) d8 (dex) =="
"$J/java" -cp "$B/lib/d8.jar" com.android.tools.r8.D8 \
  --release --min-api 24 \
  --lib "$T/platforms/android-35/android.jar" \
  --output "$OUT" \
  $(find "$OUT/classes" -name "*.class")

echo "== 5) inject classes.dex =="
python3 - "$OUT/base.apk" "$OUT/classes.dex" <<'PYEOF'
import sys, zipfile, shutil, os
apk, dex = sys.argv[1], sys.argv[2]
tmp = apk + ".tmp"
with zipfile.ZipFile(apk, "r") as zin, zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as zout:
    for item in zin.infolist():
        zout.writestr(item, zin.read(item.filename))
    zout.write(dex, "classes.dex")
shutil.move(tmp, apk)
print("classes.dex injected:", os.path.getsize(apk), "bytes")
PYEOF

echo "== 6) zipalign =="
"$B/zipalign" -f -p 4 "$OUT/base.apk" "$OUT/aligned.apk"

echo "== 7) keystore + apksigner =="
KS="$OUT/ava.keystore"
if [ ! -f "$KS" ]; then
  "$J/keytool" -genkeypair -v -keystore "$KS" -storepass avaai123456 -alias avaai \
    -keyalg RSA -keysize 2048 -validity 10950 \
    -dname "CN=Abtinz_art, OU=AVA.ai, O=Abtinz_art, L=Tehran, C=IR" >/dev/null 2>&1
fi
"$J/java" -jar "$B/lib/apksigner.jar" sign \
  --ks "$KS" --ks-pass pass:avaai123456 --ks-key-alias avaai \
  --out "$OUT/AVA.ai.apk" "$OUT/aligned.apk"
"$J/java" -jar "$B/lib/apksigner.jar" verify --verbose "$OUT/AVA.ai.apk" | head -6

echo "APK: $OUT/AVA.ai.apk"
echo "BUILD_OK"
