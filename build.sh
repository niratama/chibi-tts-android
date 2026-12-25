#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-$HOME/tools/android-sdk}"
NDK="${ANDROID_NDK_HOME:-$HOME/tools/android-ndk-r27}"
WABT="${WABT_HOME:-$HOME/tools/wabt}"
SIMDE="${SIMDE_HOME:-$HOME/tools/simde}"
BT="$SDK/build-tools/34.0.0"
AJAR="$SDK/platforms/android-34/android.jar"
CARGO="${CARGO:-$HOME/.cargo/bin/cargo}"
BUILD="$ROOT_DIR/.build"
OUT="$ROOT_DIR/chibi-tts-android.apk"
KEYSTORE="$ROOT_DIR/debug.keystore"
LINKER="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android28-clang"
AR="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-ar"

for f in \
  chibi-tts-int8.gguf \
  chibi-yomi-int8.gguf \
  words.tsv \
  lexibit/lexibit.wasm \
  lexibit/dictionary.lyx \
  lexibit/lexibit-yomi-fast.lbq \
  lexibit/NOTICE.txt; do
  if [ ! -s "$ROOT_DIR/models/$f" ]; then
    echo "missing models/$f — run ./fetch-models.sh" >&2
    exit 1
  fi
done

if [ ! -x "$WABT/bin/wasm2c" ]; then
  echo "missing wasm2c at $WABT/bin/wasm2c (set WABT_HOME)" >&2
  exit 1
fi
if [ ! -f "$SIMDE/simde/wasm/simd128.h" ]; then
  echo "missing SIMDe headers at $SIMDE/simde/wasm/simd128.h (set SIMDE_HOME)" >&2
  exit 1
fi

rm -rf "$BUILD"
mkdir -p "$BUILD/w2c" "$BUILD/classes" "$BUILD/dex" "$BUILD/gen" "$BUILD/assets/models/lexibit" "$BUILD/lib/arm64-v8a"

echo "[1/6] Compiling lexibit.wasm -> native ARM64 static lib (wasm2c + SIMDe)..."
"$WABT/bin/wasm2c" "$ROOT_DIR/models/lexibit/lexibit.wasm" -n lexibit -o "$BUILD/w2c/lexibit_w2c.c"
W2C_CFLAGS=(
  -O2 -mcpu=cortex-a53 -fPIC
  -I"$BUILD/w2c"
  -I"$WABT/include"
  -I"$WABT/share/wabt/wasm2c"
  -I"$SIMDE"
)
"$LINKER" "${W2C_CFLAGS[@]}" -c "$BUILD/w2c/lexibit_w2c.c" -o "$BUILD/w2c/lexibit_w2c.o"
"$LINKER" "${W2C_CFLAGS[@]}" -c "$ROOT_DIR/native/c/lexibit_shim.c" -o "$BUILD/w2c/lexibit_shim.o"
"$LINKER" "${W2C_CFLAGS[@]}" -c "$WABT/share/wabt/wasm2c/wasm-rt-impl.c" -o "$BUILD/w2c/wasm-rt-impl.o"
"$LINKER" "${W2C_CFLAGS[@]}" -c "$WABT/share/wabt/wasm2c/wasm-rt-mem-impl.c" -o "$BUILD/w2c/wasm-rt-mem-impl.o"
"$AR" rcs "$BUILD/w2c/liblexibit_w2c.a" \
  "$BUILD/w2c/lexibit_w2c.o" \
  "$BUILD/w2c/lexibit_shim.o" \
  "$BUILD/w2c/wasm-rt-impl.o" \
  "$BUILD/w2c/wasm-rt-mem-impl.o"

echo "[2/6] Building libchibitts.so (aarch64-linux-android, cortex-a53)..."
(cd "$ROOT_DIR" && \
  CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$LINKER" \
  RUSTFLAGS="-C target-cpu=cortex-a53 -L native=$BUILD/w2c -l static=lexibit_w2c" \
  "$CARGO" build --release -p chibi-tts-jni --features lexibit --target aarch64-linux-android)

cp "$ROOT_DIR/models/chibi-tts-int8.gguf" "$BUILD/assets/models/"
cp "$ROOT_DIR/models/chibi-yomi-int8.gguf" "$BUILD/assets/models/"
cp "$ROOT_DIR/models/words.tsv" "$BUILD/assets/models/"
cp "$ROOT_DIR/models/lexibit/dictionary.lyx" "$BUILD/assets/models/lexibit/"
cp "$ROOT_DIR/models/lexibit/lexibit-yomi-fast.lbq" "$BUILD/assets/models/lexibit/"
cp "$ROOT_DIR/models/lexibit/NOTICE.txt" "$BUILD/assets/models/lexibit/"
cp "$ROOT_DIR/target/aarch64-linux-android/release/libchibitts.so" "$BUILD/lib/arm64-v8a/"

echo "[3/6] Compiling resources (aapt2)..."
"$BT/aapt2" compile --dir "$ROOT_DIR/android/res" -o "$BUILD/res.zip"
"$BT/aapt2" link \
  -I "$AJAR" \
  --manifest "$ROOT_DIR/android/AndroidManifest.xml" \
  -A "$BUILD/assets" \
  -0 .gguf -0 .tsv -0 .lyx -0 .lbq \
  --java "$BUILD/gen" \
  -o "$BUILD/base.apk" \
  "$BUILD/res.zip"

echo "[4/6] Compiling Java & DEX (javac + d8)..."
find "$ROOT_DIR/android/src" "$BUILD/gen" -name '*.java' > "$BUILD/sources.txt"
javac -source 11 -target 11 -classpath "$AJAR" -d "$BUILD/classes" @"$BUILD/sources.txt"
find "$BUILD/classes" -name '*.class' > "$BUILD/classes.txt"
"$BT/d8" --min-api 28 --lib "$AJAR" --output "$BUILD/dex" @"$BUILD/classes.txt"

echo "[5/6] Packaging & aligning APK..."
python3 - "$BUILD/base.apk" "$BUILD/dex/classes.dex" "$BUILD/lib/arm64-v8a/libchibitts.so" <<'PY'
import sys, zipfile
apk_path, dex_path, so_path = sys.argv[1:4]
with zipfile.ZipFile(apk_path, "a") as zf:
    zf.write(dex_path, "classes.dex", compress_type=zipfile.ZIP_DEFLATED)
    zf.write(so_path, "lib/arm64-v8a/libchibitts.so", compress_type=zipfile.ZIP_STORED)
PY

"$BT/zipalign" -f -p 4 "$BUILD/base.apk" "$BUILD/aligned.apk"

echo "[6/6] Signing APK..."
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -v -keystore "$KEYSTORE" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
rm -f "$OUT.idsig"
"$BT/apksigner" sign --v4-signing-enabled false --ks "$KEYSTORE" --ks-pass pass:android --key-pass pass:android \
  --out "$OUT" "$BUILD/aligned.apk"

ls -lh "$OUT"
echo "Done: $OUT"
