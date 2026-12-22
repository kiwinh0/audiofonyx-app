#!/usr/bin/env bash
# Source this file before building AudioFonyx on macOS with Apple silicon.
# It only affects the current shell; it does not install software or change profiles.

if [ "$(uname -s)" != Darwin ] || [ "$(uname -m)" != arm64 ]; then
    printf '%s\n' 'This setup script is for macOS on Apple silicon.' >&2
    return 1 2>/dev/null || exit 1
fi

export JAVA_HOME="/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home"
export ANDROID_HOME="$HOME/Library/Android/sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"

_audiofonyx_add_path() {
    case ":${PATH-}:" in
        *":$1:"*) ;;
        *) PATH="$1${PATH:+:$PATH}" ;;
    esac
}
_audiofonyx_add_path /opt/homebrew/bin
_audiofonyx_add_path "$HOME/.cargo/bin"
_audiofonyx_add_path /opt/homebrew/opt/rustup/bin
_audiofonyx_add_path "$ANDROID_HOME/platform-tools"
_audiofonyx_add_path "$JAVA_HOME/bin"
export PATH
unset -f _audiofonyx_add_path
