**A new look, and your account in the app**

The app has a new design from end to end, and you can look after your account and your [Audiofonyx Server](https://github.com/kiwinh0/audiofonyx) without opening the web page.

### New

- A new layout: covers from edge to edge, the player and the five sections joined at the bottom, and search and your account at the top.
- "How long have you got?" on the home screen: choose the minutes and it plays songs of your library that fit in them.
- Your account: photo, password, two-step verification, open sessions, access tokens and media clients. The app asks for your password, does not save it, and closes this part after 15 minutes without use.
- Administrators can manage the server: its downloads, requests, users, library scan, storage, tools and updates.
- Podcasts open with the episode you left halfway and the newest episodes of your shows. An episode resumes where you left it on another device.
- Playlists show the covers of their records, and the catalog in Discover shows its covers.

### Improved

- Tabs fit the screen, and genre, year and order are chosen in one place, so there are no rows of buttons to swipe.
- The app asks to show notifications on the first download, and a failed download says why.
- Android Auto says what is wrong instead of showing a generic error.
- The player no longer shows the next song at its foot.

### Fixed

- Opening the podcasts, or an album with several discs, no longer closes the app.
- Artist pictures show again, also in Android Auto.
- Playback that fails and access tokens that are rejected are reported, and downloads keep running.
- When a proxy answers that the server is down, the app plays your downloads.

### Install

1. Download `audiofonyx-v0.1.0-beta.3.apk` on a phone with Android 8.0 or later.
2. Open it. It installs over the previous beta and keeps your accounts and downloads.

Use it with server v0.1.0-beta.13 or later: with an older one, playlist covers and shared podcast progress may be missing. Passkeys, restoring a backup and choosing library folders are only on the web page.

The new screens were checked on an emulator, not on a physical phone. Changing the photo or the password, turning on two-step verification, creating users and updating tools from the app have not been tried for real, and the Android Auto interface has not been verified in a car.

`SHA256SUMS` lists the checksums of the files, and `third-party-notices.zip` holds the licenses and notices collected for third-party components. That collection is still under review.
