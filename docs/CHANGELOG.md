# Changelog

## Unreleased — Android-only source baseline

- Native Audiofonyx Server account connection, catalog, playback, favorites, playlists, podcasts and downloads.
- Shared Android and Android Auto media session, with account-isolated media access and queue recovery.
- Covers are requested at 800 pixels, which saves data, shows a sharper cover in the player and also covers originals over the 4 MB limit. This needs a server that supports the `size` parameter; earlier servers keep sending the original.
- On a private `http://` server, the app asks again to trust the network when it changes, instead of failing without a word.
- After a server outage the app reconnects by itself. A failed attempt no longer breaks a queue that is playing from downloads.
- Interrupted downloads continue when the app opens or reconnects; paused ones stay paused.
- Rotating the phone no longer interrupts a sign-in or closes the open album, artist, form or request.
- Recent episodes show their own progress.
- Android Auto can play an item it remembers from before the app was closed.
- Streaming keeps the network awake with the screen off, and seeking during a crossfade cancels it.
- A media button no longer starts the app when there is nothing to play.
- Playlists of up to 10,000 songs, podcasts with many episodes and titles with control characters work. An unknown server name is reported as unreachable.
- English and Spanish UI, explicit stream quality changes and guarded position-aware playback.
- Android development version `0.1.0-dev.44`; see [test evidence](TESTING.md) for what has been verified and [the roadmap](ROADMAP.md) for outstanding acceptance.

No APK or AAB has been published. The earlier desktop and multi-provider development history is archived separately.
