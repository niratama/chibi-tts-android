#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-$HOME/tools/android-sdk}"
NDK="${ANDROID_NDK_HOME:-$HOME/tools/android-ndk-r27}"
BT="$SDK/build-tools/34.0.0"
AJAR="$SDK/platforms/android-34/android.jar"
CARGO="${CARGO:-$HOME/.cargo/bin/cargo}"
BUILD="$ROOT_DIR/.build"
OUT="$ROOT_DIR/chibi-tts-android.apk"
KEYSTORE="$ROOT_DIR/debug.keystore"
LINKER="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android28-clang"

for f in chibi-tts-int8.gguf chibi-yomi-int8.gguf words.tsv; do
  if [ ! -s "$ROOT_DIR/models/$f" ]; then
    echo "missing models/$f — run ./fetch-models.sh" >&2
    exit 1
  fi
done

echo "[1/5] Building libchibitts.so (aarch64-linux-android, cortex-a53)..."
(cd "$ROOT_DIR" && \
  CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$LINKER" \
  RUSTFLAGS="-C target-cpu=cortex-a53" \
  "$CARGO" build --release -p chibi-tts-jni --target aarch64-linux-android)

rm -rf "$BUILD"
mkdir -p "$BUILD/classes" "$BUILD/dex" "$BUILD/gen" "$BUILD/assets/models" "$BUILD/lib/arm64-v8a"
cp "$ROOT_DIR/models/chibi-tts-int8.gguf" "$BUILD/assets/models/"
cp "$ROOT_DIR/models/chibi-yomi-int8.gguf" "$BUILD/assets/models/"
cp "$ROOT_DIR/models/words.tsv" "$BUILD/assets/models/"
cp "$ROOT_DIR/target/aarch64-linux-android/release/libchibitts.so" "$BUILD/lib/arm64-v8a/"

echo "[2/5] Compiling resources (aapt2)..."
"$BT/aapt2" compile --dir "$ROOT_DIR/android/res" -o "$BUILD/res.zip"
"$BT/aapt2" link \
  -I "$AJAR" \
  --manifest "$ROOT_DIR/android/AndroidManifest.xml" \
  -A "$BUILD/assets" \
  -0 .gguf -0 .tsv \
  --java "$BUILD/gen" \
  -o "$BUILD/base.apk" \
  "$BUILD/res.zip"

echo "[3/5] Compiling Java & DEX (javac + d8)..."
find "$ROOT_DIR/android/src" "$BUILD/gen" -name '*.java' > "$BUILD/sources.txt"
javac -source 11 -target 11 -classpath "$AJAR" -d "$BUILD/classes" @"$BUILD/sources.txt"
find "$BUILD/classes" -name '*.class' > "$BUILD/classes.txt"
"$BT/d8" --min-api 28 --lib "$AJAR" --output "$BUILD/dex" @"$BUILD/classes.txt"

echo "[4/5] Packaging & aligning APK..."
python3 - "$BUILD/base.apk" "$BUILD/dex/classes.dex" "$BUILD/lib/arm64-v8a/libchibitts.so" <<'PY'
import sys, zipfile
apk_path, dex_path, so_path = sys.argv[1:4]
with zipfile.ZipFile(apk_path, "a") as zf:
    zf.write(dex_path, "classes.dex", compress_type=zipfile.ZIP_DEFLATED)
    zf.write(so_path, "lib/arm64-v8a/libchibitts.so", compress_type=zipfile.ZIP_STORED)
PY

"$BT/zipalign" -f -p 4 "$BUILD/base.apk" "$BUILD/aligned.apk"

echo "[5/5] Signing APK..."
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -v -keystore "$KEYSTORE" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:android --key-pass pass:android \
  --out "$OUT" "$BUILD/aligned.apk"

ls -lh "$OUT"
echo "Done: $OUT"
