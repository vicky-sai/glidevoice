#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROJECT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
TINYASR_DIR="${TINYASR_DIR:-/home/antigravity/tinyasr-src}"
NDK="${ANDROID_NDK_HOME:-/opt/android-sdk/ndk/30.0.16248370}"
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
API=24
OUT_DIR="$PROJECT_DIR/app/src/main/jniLibs/arm64-v8a"

mkdir -p "$OUT_DIR"

export CC_aarch64_linux_android="$TOOLCHAIN/bin/aarch64-linux-android${API}-clang"
export AR_aarch64_linux_android="$TOOLCHAIN/bin/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CC_aarch64_linux_android"
export RUSTFLAGS="-C target-feature=+neon"

echo "==> Building libtinyasr.a (aarch64-linux-android, release, c-api)..."
cargo build \
  --manifest-path "$TINYASR_DIR/Cargo.toml" \
  --release \
  --features c-api \
  --target aarch64-linux-android

echo "==> Linking libtinyasr_jni.so (16KB page aligned)..."
"$CC_aarch64_linux_android" \
  -O3 -shared -fPIC \
  -I"$TINYASR_DIR/include" \
  -Wl,-z,max-page-size=16384 \
  -Wl,--gc-sections \
  "$PROJECT_DIR/app/src/main/jni/tinyasr_jni.c" \
  -Wl,--whole-archive "$TINYASR_DIR/target/aarch64-linux-android/release/libtinyasr.a" -Wl,--no-whole-archive \
  -lm -ldl -llog \
  -o "$OUT_DIR/libtinyasr_jni.so"

"$TOOLCHAIN/bin/llvm-strip" --strip-unneeded "$OUT_DIR/libtinyasr_jni.so"
ls -lh "$OUT_DIR/libtinyasr_jni.so"
