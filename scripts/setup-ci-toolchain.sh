#!/usr/bin/env bash
# Install the toolchain the Android build needs on a GitHub-hosted Ubuntu runner.
set -euo pipefail

RUST_VERSION="1.100.1"
CARGO_NDK_VERSION="4.1.2"
UNIFFI_VERSION="0.33.0"
NDK_VERSION="28.2.13676358"

: "${ANDROID_HOME:?}" "${GITHUB_ENV:?}" "${JAVA_HOME_21_X64:?}"

rustup toolchain install "$RUST_VERSION" --profile minimal \
	--component rustfmt,clippy \
	--target aarch64-linux-android,armv7-linux-androideabi,x86_64-linux-android,i686-linux-android
export RUSTUP_TOOLCHAIN="$RUST_VERSION"

"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" \
	"platforms;android-37.1" "build-tools;36.0.0" "ndk;$NDK_VERSION" >/dev/null

cargo install --locked "cargo-ndk@$CARGO_NDK_VERSION"
cargo install --locked "uniffi@$UNIFFI_VERSION" --features cli

{
	echo "RUSTUP_TOOLCHAIN=$RUST_VERSION"
	echo "JAVA_HOME=$JAVA_HOME_21_X64"
	echo "ANDROID_NDK_HOME=$ANDROID_HOME/ndk/$NDK_VERSION"
} >>"$GITHUB_ENV"
