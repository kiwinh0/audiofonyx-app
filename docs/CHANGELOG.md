# Changelog

## Unreleased — Android-only source baseline

- A welcome screen on first use, and a redesigned connection screen.
- Sign in with a username and password, including two-step verification, or with an access token.
- Native Audiofonyx Server account connection, catalog, playback, favorites, playlists, podcasts and downloads.
- Shared Android and Android Auto media session, with account-isolated media access and queue recovery.
- Covers are requested at 800 pixels, which saves data, shows a sharper cover in the player and also covers originals over the 4 MB limit. This needs a server that supports the `size` parameter; earlier servers keep sending the original.
- On a private `http://` server, the app asks again to trust the network when it changes, instead of failing without a word.
- After a server outage the app reconnects by itself. A failed attempt no longer breaks a queue that is playing from downloads.
- Interrupted downloads continue when the app opens or reconnects; paused ones stay paused.
- Rotating the phone no longer interrupts a sign-in or closes the open album, artist, form or request.
- A new layout: covers from edge to edge, the player and the five sections joined in one bar at the bottom, search and your account at the top, and one style that follows the player.
- "How long have you got?" on the home screen: choose the minutes and it plays songs of your library that fit in them.
- Tabs are joined in one group that fits the screen, and genre, year and order are chosen in one place, so no row of buttons has to be swiped.
- The catalog in Discover shows its covers. They come straight from the image server of the catalog, without anything of your account.
- Podcasts open with the episode you left halfway and the newest episodes of your shows.
- The player no longer shows the next track at its foot.
- Recent episodes show their own progress.
- Podcast progress is kept in step with the server, so an episode resumes where it was left on another device.
- A playlist shows the covers of its records.
- The app asks to show notifications on the first download, and a failed download says why.
- Android Auto says what is wrong instead of showing a generic error, and long lists are read once.
- Opening the podcasts, or an album with several discs, no longer closes the app.
- Android Auto can play an item it remembers from before the app was closed.
- Streaming keeps the network awake with the screen off, and seeking during a crossfade cancels it.
- A media button no longer starts the app when there is nothing to play.
- Playlists of up to 10,000 songs, podcasts with many episodes and titles with control characters work. An unknown server name is reported as unreachable.
- Your profile shows your name and picture, and you can change the picture without typing the password (server 0.1.0-beta.22). The security of the account is managed on the web.
- Sign out from the account menu; the server forgets the key of the phone.
- An About page with the version, the server, the news, the licence and how to report a problem.
- The administration of the server is done on the web only.
- Downloads of the server in progress take their cover from the whole album.
- UI in 20 languages, explicit stream quality changes and guarded position-aware playback.
- Android development version `0.1.0-dev.44`; see [test evidence](TESTING.md) for what has been verified and [the roadmap](ROADMAP.md) for outstanding acceptance.

Signed APKs are published on the [releases page](https://github.com/kiwinh0/audiofonyx-app/releases), starting with `v0.1.0-beta.1`. No AAB has been published. The earlier desktop and multi-provider development history is archived separately.
