#!/usr/bin/env bash
# Kompilasi Rust untuk Android. Butuh ANDROID_NDK_HOME.
set -euo pipefail
cd "$(dirname "$0")/rust"
NDK="${ANDROID_NDK_HOME:?Setel ANDROID_NDK_HOME ke folder NDK}"
BIN=$(echo "$NDK"/toolchains/llvm/prebuilt/*/bin)
build() { # target rust, prefiks clang, ABI
  local up low; low=${1//-/_}; up=${low^^}
  export "CC_$low=$BIN/${2}30-clang" "AR_$low=$BIN/llvm-ar" "CARGO_TARGET_${up}_LINKER=$BIN/${2}30-clang"
  export "CARGO_TARGET_${up}_RUSTFLAGS=-C link-arg=-Wl,-z,max-page-size=16384"
  rustup target add "$1"
  cargo build --release --locked --target "$1"
  mkdir -p "../app/src/main/jniLibs/$3"
  cp "target/$1/release/libterjun.so" "../app/src/main/jniLibs/$3/"
}
build aarch64-linux-android aarch64-linux-android arm64-v8a
build armv7-linux-androideabi armv7a-linux-androideabi armeabi-v7a
