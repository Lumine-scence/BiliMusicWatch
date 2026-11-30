#!/bin/bash
# BiliWatch 构建：aapt2 → javac → d8 → zip → apksigner
set -e
ROOT="$(cd "$(dirname "$0")" && pwd)"
SDK="$ROOT/../sdk/android.jar"
ZXING="$ROOT/libs/core-3.5.3.jar"
OUT="$ROOT/out"
PKG="io.github.bilimusic"
SUFFIX=""
while getopts "p:" opt; do case $opt in p) SUFFIX="$OPTARG";; esac; done
[ -n "$SUFFIX" ] && PKG="$PKG.$SUFFIX"

rm -rf "$OUT"; mkdir -p "$OUT"/{gen,classes,dex,res}

echo "=== 1/6 aapt2 compile ==="
aapt2 compile --dir "$ROOT/res" -o "$OUT/res/resources.zip"

echo "=== 2/6 aapt2 link (pkg=$PKG) ==="
MAN="$ROOT/AndroidManifest.xml"
if [ -n "$SUFFIX" ]; then
  sed "s/package=\"io.github.bilimusic\"/package=\"$PKG\"/" "$MAN" > "$OUT/AndroidManifest.xml"
  MAN="$OUT/AndroidManifest.xml"
fi
aapt2 link -o "$OUT/unsigned.apk" -I "$SDK" --manifest "$MAN" \
  --java "$OUT/gen" "$OUT/res/resources.zip" --auto-add-overlay

echo "=== 3/6 javac ==="
find "$ROOT/src" "$OUT/gen" -name "*.java" > "$OUT/sources.txt"
set +e
javac -source 8 -target 8 -nowarn -bootclasspath "$SDK" \
  -classpath "$SDK:$ZXING" -d "$OUT/classes" @"$OUT/sources.txt" 2> "$OUT/javac.log"
RC=$?
set -e
if [ $RC -ne 0 ] || grep -q "error:" "$OUT/javac.log"; then
  echo "!!! javac 失败 !!!"; grep -A2 "error:" "$OUT/javac.log" | head -40; exit 1
fi
echo "  ok: $(find "$OUT/classes" -name '*.class' | wc -l) classes"

echo "=== 4/6 展开 zxing ==="
mkdir -p "$OUT/libs"
( cd "$OUT/libs" && unzip -qo "$ZXING" )
rm -rf "$OUT/libs/META-INF" "$OUT/libs/module-info.class"

echo "=== 5/6 d8 ==="
find "$OUT/classes" "$OUT/libs" -name "*.class" > "$OUT/classlist.txt"
d8 --min-api 19 --output "$OUT/dex" @"$OUT/classlist.txt" --lib "$SDK" 2>&1 | grep -v "^Warning" || true

python3 - "$OUT/unsigned.apk" "$OUT/dex/classes.dex" <<'PY'
import sys,zipfile,shutil,os
apk,dex=sys.argv[1],sys.argv[2]
tmp=apk+".tmp"; shutil.copy(apk,tmp)
with zipfile.ZipFile(tmp,'a',zipfile.ZIP_DEFLATED) as z: z.write(dex,'classes.dex')
shutil.move(tmp,apk); print("  dex:",os.path.getsize(dex),"bytes")
PY

echo "=== 6/6 签名 ==="
KS="$ROOT/../keys/test.jks"
apksigner sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --ks-key-alias androiddebugkey --out "$OUT/app-release.apk" "$OUT/unsigned.apk"
apksigner verify "$OUT/app-release.apk" && echo "  签名 OK"
aapt2 dump badging "$OUT/app-release.apk" 2>/dev/null | head -2
ls -lh "$OUT/app-release.apk"
