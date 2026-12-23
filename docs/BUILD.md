# Build AudioFonyx on macOS

The following instructions describe an Apple silicon Mac setup. The Android Gradle wrapper is the build entry point; no separate system Gradle installation is needed.

## Required toolchain

- An arm64 JDK supported by the checked-in Gradle 9.6.0 wrapper. The app compiles Java and Kotlin to JVM 17 bytecode; this is separate from the JDK used to run Gradle.
- Android SDK command-line tools, platform tools (ADB), Android SDK Platform 37.1, SDK Build Tools 36.0.0 (selected by AGP 9.5.0), and a macOS-compatible Android NDK (28.2.13676358 in the Mac setup). Build Tools 37.0.0 was also present in the verified setup; the APK verification script selects the latest tools present. Set the SDK path locally using `ANDROID_HOME` or `android/local.properties`; do not commit machine-specific paths.
- While the JNI build is in use: Rust stable, `cargo-ndk`, UniFFI bindgen **0.33.0**, and Rust targets `aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android` and `i686-linux-android`. Gradle invokes the native build and binding generation automatically.
- For car testing: a compatible Android phone and the Android Auto Desktop Head Unit (DHU), or a compatible vehicle/head unit. DHU is not needed to build an APK.

The verified Apple silicon development setup uses OpenJDK 21, the Android command-line tools, and the required SDK platform, build tools, Platform-Tools, and NDK. Gradle 9.6.0 was verified through the wrapper. Rust 1.100.1, the four Android targets, cargo-ndk 4.1.2, and UniFFI bindgen 0.33.0 are available. DHU 2.0 is installed for later car testing. On a new machine, provision the Android packages after reviewing and accepting the [Android SDK License Agreement](https://developer.android.com/studio/terms). Environment verification is separate from the APK build and device validation.

## Verify the build

After configuring the toolchain, run these commands from the repository root. The helper activates the Homebrew JDK and rustup plus the standard Android SDK path in the current shell without editing a shell profile.

```sh
source scripts/android-env-macos.sh
java -version
rustup target list --installed
cargo ndk --version
uniffi-bindgen --version
adb version
cd android
./gradlew --version
./gradlew :app:assembleDebug
```

The standard output is `android/app/build/outputs/apk/debug/app-debug.apk` relative to the repository root. Building and installing an APK are separate from validating login, playback and Android Auto. Protect the existing signing identity for upgrades: a debug build signed with a different key should not be installed by uninstalling the user's current app. Never store signing material in the repository.

## Test on a personal phone

Add `-PphoneTest` to build a separate debug app, `org.audiofonyx.app.dev`, labelled AudioFonyx Dev. It installs next to a normal AudioFonyx install and shares no data with it.

```sh
./gradlew :app:assembleDebug -PphoneTest
```

It writes to the same `app-debug.apk` path as a normal debug build, so rebuild with the flag before installing on the phone.
