#!/usr/bin/env bash
set -euo pipefail

PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
JNI_LIBS="$PROJECT_ROOT/android/app/src/main/jniLibs"
KOTLIN_BINDINGS="$PROJECT_ROOT/android/app/src/main/generated/uniffi"
RUST_LIBRARY="$JNI_LIBS/arm64-v8a/libaudiofonyx_ffi.so"

command -v cargo >/dev/null || { echo "Rust Cargo is required." >&2; exit 1; }
command -v cargo-ndk >/dev/null || { echo "cargo-ndk is required." >&2; exit 1; }
command -v uniffi-bindgen >/dev/null || { echo "uniffi-bindgen 0.33 is required." >&2; exit 1; }
UNIFFI_VERSION="$(uniffi-bindgen --version)"
[[ "$UNIFFI_VERSION" == *"0.33.0"* ]] || {
  echo "Expected uniffi-bindgen 0.33.0; found: $UNIFFI_VERSION" >&2
  exit 1
}

cargo ndk \
  -t arm64-v8a \
  -t armeabi-v7a \
  -t x86_64 \
  -t x86 \
  -o "$JNI_LIBS" \
  build --locked -p audiofonyx-ffi --release

mkdir -p "$KOTLIN_BINDINGS"
uniffi-bindgen generate \
  --library "$RUST_LIBRARY" \
  --language kotlin \
  --no-format \
  --out-dir "$KOTLIN_BINDINGS"
