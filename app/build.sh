#!/bin/bash
set -e
cd "$(dirname "$0")"

SDK=/home/user/android/sdk
BT=$SDK/android-14
JDK=$SDK/jdk-17.0.21.1+2
PLAT=$SDK/android-13/android.jar
OUT=build

rm -rf $OUT
mkdir -p $OUT/gen $OUT/obj $OUT/apk

echo "== 1/5 编译资源 =="
$BT/aapt2 compile --dir res -o $OUT/res.zip

echo "== 2/5 链接清单与资源 =="
$BT/aapt2 link -o $OUT/base.apk \
  -I $PLAT \
  --manifest AndroidManifest.xml \
  --java $OUT/gen \
  --min-sdk-version 21 \
  --target-sdk-version 33 \
  --version-code 49 --version-name 1.2.4 \
  $OUT/res.zip

echo "== 3/5 javac =="
SRCS=$(find src $OUT/gen -name '*.java')
$JDK/bin/javac -source 8 -target 8 -bootclasspath $PLAT -encoding UTF-8 -d $OUT/obj $SRCS 2>&1 | grep -v "bootstrap class path" || true
ls $OUT/obj/com/arco/handy | head

echo "== 4/5 d8 dex =="
CLASSES=$(find $OUT/obj -name '*.class')
$JDK/bin/java -cp $BT/lib/d8.jar com.android.tools.r8.D8 \
  --release --min-api 21 --lib $PLAT --output $OUT/apk $CLASSES

echo "== 5/5 打包 dex + 对齐 + 签名 =="
python3 - "$OUT" <<'PY'
import sys, zipfile, shutil, os
out = sys.argv[1]
src = os.path.join(out, 'base.apk')
dst = os.path.join(out, 'unaligned.apk')
dex = os.path.join(out, 'apk', 'classes.dex')
shutil.copy(src, dst)
z = zipfile.ZipFile(dst, 'a', zipfile.ZIP_STORED)
z.write(dex, 'classes.dex')
z.close()
print('dex injected', os.path.getsize(dst))
PY

$BT/zipalign -f 4 $OUT/unaligned.apk $OUT/aligned.apk

if [ ! -f arco.keystore ]; then
  $JDK/bin/keytool -genkeypair -keystore arco.keystore -alias arco \
    -keyalg RSA -keysize 2048 -validity 12000 \
    -storepass "${KS_PASS:?请先 export KS_PASS=你的签名密码}" -keypass "${KS_PASS:?请先 export KS_PASS=你的签名密码}" \
    -dname "CN=Arco Handy, OU=DIY, O=Arco, L=Local, C=CN"
fi

$JDK/bin/java -jar $BT/lib/apksigner.jar sign \
  --ks arco.keystore --ks-pass pass:"${KS_PASS:?请先 export KS_PASS=你的签名密码}" --key-pass pass:"${KS_PASS:?请先 export KS_PASS=你的签名密码}" \
  --out ARCO3D-1.2.4.apk $OUT/aligned.apk

$JDK/bin/java -jar $BT/lib/apksigner.jar verify --print-certs ARCO3D-1.2.4.apk | head -6
ls -lh ARCO3D-1.2.4.apk
echo "== 完成 =="
