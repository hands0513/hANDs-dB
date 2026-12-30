#!/usr/bin/env bash
# Build hANDs#dB desktop fat jar (Kotlin/JVM + Swing, zero dependencies).
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-$HOME/workspace/android-toolchain/jdk17}"
KOTLINC="${KOTLINC:-$HOME/workspace/android-toolchain/kotlinc/bin/kotlinc}"
OUT_DIR="${OUT_DIR:-$HOME/workspace/your_files/yin-le-shi-pin-mo-ban-dao-chu}"
mkdir -p build "$OUT_DIR"
"$KOTLINC" src/Core.kt src/AiFootage.kt src/Render.kt src/Main.kt \
  -include-runtime -d build/hANDs-dB-desktop-v0.1.0.jar
cp build/hANDs-dB-desktop-v0.1.0.jar "$OUT_DIR/"
echo "built: $OUT_DIR/hANDs-dB-desktop-v0.1.0.jar"
