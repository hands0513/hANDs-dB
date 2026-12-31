#!/usr/bin/env bash
# Build hANDs#dB desktop fat jar 0.1.5.9 (Kotlin/JVM + Swing + ONNX Runtime).
# Fat jar = app + Kotlin runtime + ORT classes/natives (win-x64, linux-x64,
# linux-aarch64 only; pdb/dSYM/osx stripped) + bundled whisper-tiny model,
# vocab.json and merges.txt as jar resources.
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-$HOME/workspace/android-toolchain/jdk17}"
KOTLINC="${KOTLINC:-$HOME/workspace/android-toolchain/kotlinc/bin/kotlinc}"
OUT_DIR="${OUT_DIR:-$HOME/workspace/your_files/yin-le-shi-pin-mo-ban-dao-chu}"
VERSION="0.1.5.9"
ORT_JAR="vendor/onnxruntime-1.20.0.jar"
mkdir -p build vendor "$OUT_DIR"
if [ ! -f "$ORT_JAR" ]; then
  echo "downloading ONNX Runtime 1.20.0 from Maven Central…"
  curl -fL -o "$ORT_JAR.part" \
    https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime/1.20.0/onnxruntime-1.20.0.jar
  mv "$ORT_JAR.part" "$ORT_JAR"
fi
"$KOTLINC" src/Core.kt src/AiFootage.kt src/Render.kt src/WhisperAlign.kt src/Community.kt src/Main.kt \
  -cp "$ORT_JAR" -include-runtime -d build/app.jar
python3 - "$ORT_JAR" "build/hANDs-dB-desktop-v$VERSION.jar" <<'PYEOF'
import os, sys, zipfile
ort_jar, out = sys.argv[1], sys.argv[2]
keep_native = ("ai/onnxruntime/native/win-x64/onnxruntime.dll",
               "ai/onnxruntime/native/win-x64/onnxruntime4j_jni.dll",
               "ai/onnxruntime/native/linux-x64/",
               "ai/onnxruntime/native/linux-aarch64/")
def ort_keep(name):
    if name.startswith("META-INF/"):
        return False
    if name.startswith("ai/onnxruntime/native/"):
        return name.startswith(keep_native)
    return True
seen = set()
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as z:
    # app jar first (carries META-INF/MANIFEST.MF with Main-Class)
    with zipfile.ZipFile("build/app.jar") as app:
        for info in app.infolist():
            if info.filename in seen:
                continue
            seen.add(info.filename)
            z.writestr(info.filename, app.read(info.filename))
    with zipfile.ZipFile(ort_jar) as ort:
        for info in ort.infolist():
            if info.filename in seen or not ort_keep(info.filename):
                continue
            seen.add(info.filename)
            z.writestr(info.filename, ort.read(info.filename))
    # bundled whisper-tiny model + vocab + merges as resources
    for root, _dirs, files in os.walk("resources"):
        for f in files:
            path = os.path.join(root, f)
            arc = os.path.relpath(path, "resources")
            if arc in seen:
                continue
            seen.add(arc)
            z.write(path, arc)
print("fat jar:", out)
PYEOF
cp "build/hANDs-dB-desktop-v$VERSION.jar" "$OUT_DIR/"
echo "built: $OUT_DIR/hANDs-dB-desktop-v$VERSION.jar"
ls -lh "$OUT_DIR/hANDs-dB-desktop-v$VERSION.jar"
