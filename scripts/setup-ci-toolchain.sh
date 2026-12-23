#!/usr/bin/env bash
# Install the toolchain the Android build needs on a GitHub-hosted Ubuntu runner.
# With "rust" as its argument it installs only what the Rust checks need.
set -euo pipefail

RUST_VERSION="1.100.1"
CARGO_NDK_VERSION="4.1.2"
UNIFFI_VERSION="0.33.0"
NDK_VERSION="28.2.13676358"
# The tools built from source live apart, so that CI can cache them.
TOOLS="$HOME/.android-tools"

: "${GITHUB_ENV:?}"

rustup toolchain install "$RUST_VERSION" --profile minimal \
	--component rustfmt,clippy \
	--target aarch64-linux-android,armv7-linux-androideabi,x86_64-linux-android,i686-linux-android
export RUSTUP_TOOLCHAIN="$RUST_VERSION"
echo "RUSTUP_TOOLCHAIN=$RUST_VERSION" >>"$GITHUB_ENV"
[ "${1:-}" != rust ] || exit 0

: "${ANDROID_HOME:?}" "${GITHUB_PATH:?}" "${JAVA_HOME_21_X64:?}"

"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" \
	"platforms;android-37.1" "build-tools;36.0.0" "ndk;$NDK_VERSION" >/dev/null

# Built side by side, as each takes minutes. A cached copy is left as it is.
cargo install --locked --root "$TOOLS" "cargo-ndk@$CARGO_NDK_VERSION" &
ndk_tool=$!
cargo install --locked --root "$TOOLS" "uniffi@$UNIFFI_VERSION" --features cli &
uniffi_tool=$!
wait "$ndk_tool"
wait "$uniffi_tool"
echo "$TOOLS/bin" >>"$GITHUB_PATH"

{
	echo "JAVA_HOME=$JAVA_HOME_21_X64"
	echo "ANDROID_NDK_HOME=$ANDROID_HOME/ndk/$NDK_VERSION"
} >>"$GITHUB_ENV"
