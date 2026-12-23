**First public beta of AudioFonyx for Android**

AudioFonyx is the listening app for your own [Audiofonyx Server](https://github.com/kiwinh0/audiofonyx), on Android phones and Android Auto. It does nothing without a server.

This is a beta. Testing on physical phones and with Android Auto is still in progress: so far the app has been tested mainly on an Android emulator, and the Android Auto interface has not been verified.

### What you can do

- Connect with a revocable access token from your server, with several accounts kept apart.
- Browse and search your library, and play music and podcasts.
- Use favorites and playlists, and download for offline listening.
- Share one playback session between the phone and Android Auto.
- Use the app in 20 languages.

### Install

1. Download `audiofonyx-v0.1.0-beta.1.apk` on a phone with Android 8.0 or later.
2. Open it and allow your browser or file manager to install apps when Android asks.
3. Follow [Connect to Audiofonyx Server](https://github.com/kiwinh0/audiofonyx-app/blob/main/docs/CONNECTION.md).

Android Auto normally hides apps that were not installed from Google Play. To try AudioFonyx there, turn on the developer settings of Android Auto and allow unknown sources.

If you installed a development build of AudioFonyx, this one is signed with a different key and Android will not install it over it. Uninstalling the old build deletes its saved accounts and downloads.

`SHA256SUMS` lists the checksums of the files, and `third-party-notices.zip` holds the licenses and notices collected for third-party components. That collection is still under review.
