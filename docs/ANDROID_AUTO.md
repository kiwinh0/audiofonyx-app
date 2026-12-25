# AudioFonyx on Android Auto

Android Auto is a mode of the same Android app, not a separate APK. The manifest declares media support, and Media3's `MediaLibraryService` exposes the same playback session as the phone. The head unit renders browsing and playback controls; setup, account management and the account stay on the phone; administration is done in the server's web interface.

## Validate the server-only experience

With the same candidate APK and a supported Audiofonyx Server, use Google's [Desktop Head Unit](https://developer.android.com/training/cars/testing/dhu) first, then test in a parked vehicle or compatible head unit. Check browse, voice search, media buttons, audio interruptions, reconnect with the same track and position, and offline behavior. A disconnected or switched account must never expose another account's library, queue or artwork.

### Dev.44 test boundary

The local SDK includes Google's ARM64 Desktop Head Unit 2.0. It is the
receiver, not the phone's Android Auto projection app. The installed Android
36 ARM64 image is the default AOSP image without Google Play Store; its
disposable emulator had no projection companion. Google's [DHU instructions](https://developer.android.com/training/cars/testing/dhu) require an Android
device with Android Auto installed and updated through Google Play for the
first DHU use on current Android versions. The Android Automotive OS emulator
tests an in-car operating system; it is not a substitute for this phone
projection test. The native dev.44 APK was left unchanged.

The trusted test controller exercises the app's Media3 session, not the
projected Android Auto interface. Launcher visibility, Google Assistant voice
input, vehicle media controls, physical audio, and projection reconnect remain
unverified for the server-only app.

### Parked vehicle acceptance

1. While parked, install the exact dev.44 debug APK on a compatible test
   phone and connect it to a test server with two synthetic accounts and
   different libraries. Set up the first account on the phone and cache one
   song for the offline check.
2. Connect Android Auto and open AudioFonyx from the car launcher. If a debug
   build is not listed, check the distribution rules in Google's
   [real vehicle testing guide](https://developer.android.com/training/cars/testing#test-in-real-vehicles)
   before diagnosing an app regression. Do not change options on a personal
   device for this check.
3. Browse the library, play a known song and use the head unit or steering
   wheel controls for pause, resume, and next. Try one spoken request for the
   known song. Verify the car reports and audibly plays the selected track.
4. Pause partway through and disconnect/reconnect projection. Verify the same
   song and position are available without unexpected playback. Then briefly
   interrupt server connectivity without disconnecting the car; the cached
   song should remain playable and an uncached song must not appear offline.
5. On the phone, switch to the second account or disconnect the first while
   parked. In the car, check that the previous account's queue, library and
   artwork cannot reappear. Record Android and Android Auto versions, the
   head-unit model, USB or wireless transport, and results.

Historical DHU and phone results are summarized in [Testing](TESTING.md). They do not verify the new server integration or establish Play distribution eligibility.
