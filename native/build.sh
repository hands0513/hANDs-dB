#!/bin/bash
set -o pipefail
set -e
export JAVA_HOME=~/workspace/android-toolchain/jdk17
export PATH=$JAVA_HOME/bin:$PATH
SDK=~/workspace/android-toolchain/android-sdk
BT=$SDK/build-tools/34.0.0
AJ=$SDK/platforms/android-34/android.jar
cd ~/workspace/hands-db-native
rm -rf build && mkdir -p build/gen build/classes build/dex
$BT/aapt2 compile --dir app/src/main/res -o build/res.zip
$BT/aapt2 link -o build/unsigned.apk -I $AJ --manifest app/src/main/AndroidManifest.xml --java build/gen -A app/src/main/assets build/res.zip
~/workspace/android-toolchain/kotlinc/bin/kotlinc -classpath $AJ:libs/ort-classes.jar -d build/classes app/src/main/java/com/hands/db/*.kt build/gen/com/hands/db/R.java 2>&1 | tail -30
$BT/d8 --lib $AJ --output build/dex build/classes/com/hands/db/*.class ~/workspace/android-toolchain/kotlinc/lib/kotlin-stdlib.jar libs/ort-classes.jar
cd build/dex && zip -q ../unsigned.apk classes.dex && cd ../..
# native libs (arm64) stored uncompressed-ish via zip; zipalign after
cd libs && zip -q -r ../build/unsigned.apk jni && cd ..
# move jni/arm64-v8a/*.so to lib/arm64-v8a/*.so inside apk
python3 - <<'PY'
import zipfile, shutil, os
src='build/unsigned.apk'; dst='build/unsigned2.apk'
zin=zipfile.ZipFile(src); zout=zipfile.ZipFile(dst,'w',zipfile.ZIP_DEFLATED)
for item in zin.infolist():
    data=zin.read(item.filename)
    name=item.filename
    if name.startswith('jni/'):
        name='lib/'+name[4:]
        # store .so uncompressed for direct loading
        zout.writestr(zipfile.ZipInfo(name), data, compress_type=zipfile.ZIP_STORED)
    else:
        zout.writestr(item, data)
zout.close(); zin.close(); shutil.move(dst,src)
PY
$BT/zipalign -f -p 4 build/unsigned.apk build/aligned.apk
if [ ! -f handsdb-v001.keystore ]; then
  keytool -genkeypair -keystore handsdb-v001.keystore -alias handsdb -keyalg RSA -keysize 2048 -validity 10000 -storepass handsdb123 -keypass handsdb123 -dname "CN=hANDs dB"
fi
mkdir -p ~/workspace/your_files/yin-le-shi-pin-mo-ban-dao-chu
OUT=~/workspace/your_files/yin-le-shi-pin-mo-ban-dao-chu/hANDs-dB-v0.1.5.16.apk
$BT/apksigner sign --ks handsdb-v001.keystore --ks-pass pass:handsdb123 --key-pass pass:handsdb123 --out $OUT build/aligned.apk
$BT/apksigner verify --print-certs $OUT | head -5 || true
$BT/aapt2 dump badging $OUT | head -8 || true
unzip -l $OUT | grep -E "classes.dex|libonnx|whisper|vocab" 
ls -lh $OUT
