#!/usr/bin/env bash
# Build TinyASR native libraries for arm64-v8a (never committed).
# Upstream: https://github.com/dkaraush/tinyasr (Apache-2.0)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/android/app/src/main/jniLibs/arm64-v8a"
SRC="${TINYASR_SRC:-/tmp/tinyasr-android-src}"
TINYASR_REF="${TINYASR_REF:-388ffb2eb7d3ba39d9c6b39272f2d6a47b1dc454}"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ]; then
  echo "::error::ANDROID_HOME / ANDROID_SDK_ROOT is not set"
  exit 1
fi

# 1. Pin upstream source (zero external Rust crates).
if [ ! -d "$SRC/.git" ]; then
  rm -rf "$SRC"
  git clone --quiet https://github.com/dkaraush/tinyasr.git "$SRC"
fi
git -C "$SRC" checkout --quiet "$TINYASR_REF"

# 2. Ensure Android NDK 27 is available.
NDK_HOME="$(find "$SDK/ndk" -maxdepth 1 -mindepth 1 -type d 2>/dev/null | sort -V | tail -n 1 || true)"
if [ -z "$NDK_HOME" ]; then
  yes | "$SDK/cmdline-tools/latest/bin/sdkmanager" --licenses >/dev/null 2>&1 || true
  "$SDK/cmdline-tools/latest/bin/sdkmanager" --install "ndk;27.2.12479018" >/dev/null
  NDK_HOME="$SDK/ndk/27.2.12479018"
fi
TOOLCHAIN="$NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"
CC="$TOOLCHAIN/aarch64-linux-android24-clang"

# 3. Cross-compile Rust staticlib -> shared lib.
rustup target add aarch64-linux-android >/dev/null
export CC_aarch64_linux_android="$CC"
export AR_aarch64_linux_android="$TOOLCHAIN/llvm-ar"
export RANLIB_aarch64_linux_android="$TOOLCHAIN/llvm-ranlib"
cargo build --release --manifest-path "$SRC/Cargo.toml" \
  --target aarch64-linux-android --features c-api --lib --quiet
STATIC="$SRC/target/aarch64-linux-android/release/libtinyasr.a"

mkdir -p "$OUT"
"$CC" -shared -fPIC -o "$OUT/libtinyasr.so" \
  -Wl,--whole-archive "$STATIC" -Wl,--no-whole-archive -lm -ldl

# 4. Compile the MARCUS JNI bridge against tinyasr.h and JDK jni.h.
: "${JAVA_HOME:?JAVA_HOME must point to JDK 17}"
"$CC" -shared -fPIC -O2 \
  -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" -I"$SRC/include" \
  "$ROOT/android/app/src/main/jni/tinyasr_jni.c" \
  -L"$OUT" -ltinyasr -o "$OUT/libtinyasr_jni.so"

ls -lh "$OUT"/libtinyasr*.so
