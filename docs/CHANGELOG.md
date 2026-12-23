# Changelog

## Unreleased — Android-only source baseline

- Native Audiofonyx Server account connection, catalog, playback, favorites, playlists, podcasts and downloads.
- Shared Android and Android Auto media session, with account-isolated media access and queue recovery.
- Covers are requested at 800 pixels, which saves data, shows a sharper cover in the player and also covers originals over the 4 MB limit. This needs a server that supports the `size` parameter; earlier servers keep sending the original.
- English and Spanish UI, explicit stream quality changes and guarded position-aware playback.
- Android development version `0.1.0-dev.44`; see [test evidence](TESTING.md) for what has been verified and [the roadmap](ROADMAP.md) for outstanding acceptance.

No APK or AAB has been published. The earlier desktop and multi-provider development history is archived separately.
