# AudioFonyx roadmap

## Product scope

One native Android app for Audiofonyx Server, with Android Auto support from the same app. Keep the existing Android look and playback experience. Linux desktop clients and other server providers are outside the supported product scope. This roadmap describes delivery gates, not shipped features.

## 1. Establish the Android baseline

- [x] Preserve the previous working tree in Git and keep the Android application identity.
- [x] Remove Linux desktop build and packaging paths and update active documentation.
- [x] Set up the Mac toolchain and build a transitional debug APK for all four configured ABIs.
- [x] Build the consolidated server-only debug APK on Apple silicon and verify its package ID, debug signature, Android Auto media declaration, and four native ABIs.
- [x] Remove legacy provider code and dependencies from the active Android and Rust build.

## 2. Connect to Audiofonyx Server

- [x] Implement the native Audiofonyx Server API adapter, wire it into the Android client, and verify the Rust/server contract.
- [x] Verify token login, artist/album/song browsing, and protected stream playback in the consolidated APK on an Android emulator.
- [x] Recheck native token login and own-controller playback on the Media3 trust-gated APK.
- [x] Verify that an unrelated unprivileged Android media browser cannot connect to the gated APK.
- [x] On the gated dev.41 APK and isolated API 36 emulator, verify that switching accounts stops the previous MediaSession and invalidates its old media ID, and that a revoked token is rejected when reconnecting. This does not establish immediate interruption of an already open stream.
- Verify catalog browsing, search, artwork, streaming, seeking, and queue behavior using one real supported server revision.
- Preserve secure credential storage; do not reinterpret old provider credentials, IDs, cached views, or downloads as Audiofonyx content.

## 3. Complete daily listening

- Continue the full favorites, playlists, history and podcast acceptance matrix. The [dev.42 and dev.43 evidence](TESTING.md#dev43-handoff-and-optional-seekable-mp3) covers a subset of the server-backed flows, not large-library or physical device acceptance.
- Preserve completed downloads during upgrades (dev.42 → dev.43 emulator check passed). Interrupted transfers and network changes still need separate acceptance.
- Keep features hidden or explicitly unavailable until the server contract supports them; preserve existing phone design and accessibility.

## 4. Validate Android Auto

- Reuse the phone's media session for browse, playback, queue, voice search, and resume.
- Verify empty, disconnected and account-switch states with a Desktop Head Unit.
- Verify the same candidate on a real phone and compatible head unit while parked.

## 5. Prepare a beta

- Validate clean installation and in-place upgrades without clearing data.
- Record the app build, server version, device/head unit and runtime results. The earlier consolidated debug APK was 21.2% smaller than dev.38; see the [baseline build evidence](TESTING.md#server-only-candidate-evidence) and [dev.43 evidence](TESTING.md#dev43-handoff-and-optional-seekable-mp3) for exact artifacts.
- [x] Select MIT for the application source.
- Complete distribution notice review, signing and physical-device acceptance before publishing an APK or AAB.

## Listening and interoperability audit

The required app target is still Android and Android Auto with Audiofonyx Server only. Integrate typed music and podcasts, account-scoped device tokens, deterministic paging, and explicit playback ownership against the server contracts. Keep phone and car on the same Media3 session. Check the full player, compact controls and responsive layouts without redesigning the listening surface or bringing back guided tours.

Amperfy is an optional third-party OpenSubsonic interoperability reference for the server, not a dependency, and not an AudioFonyx app platform. No real iPhone or CarPlay validation is implied.

### Required acceptance for this work

| Area | Required checks |
| --- | --- |
| Library and podcasts | Large catalog, stable ordering and pagination, search cancellation, correct artist/album artwork, separate episodes and songs across online and offline playback |
| Account isolation | Two saved accounts, independent device token and revocation, no cross-account metadata/media/queue leakage; existing downloads and cache ownership preserved |
| Player | Phone and media notification share one queue/session; no restart on layout transitions; seek and position restoration; mobile overflow, accessibility and reduced motion |
| Playback ownership | Two first-party clients, explicit resume only, interrupted connection and stale progress rejected; no queue takeover by another account |
| Android Auto | Shared session, media browsing, voice, reconnect, driver-safe controls and account switching; separate DHU and real phone/head-unit evidence, not inferred from emulator playback |
| Upgrade | Same-signature APK upgrade without clearing user data, fresh install, and migration from previously saved app state; record rollback constraints without assuming Android will accept an APK downgrade |

### Repository and release precautions

Earlier development history is retained separately; historical test revisions in these documents predate the public repository. The application repository is [kiwinh0/audiofonyx-app](https://github.com/kiwinh0/audiofonyx-app), separate from Audiofonyx Server. Verify the app remote before any push, and do not publish without approval. Keep server and app commits separate. Save test APKs and record source revision, checksum and signing identity. No release signing or app distribution is implied by debug build success. Do not copy signing keys or tokens into configuration, logs or Git. Test upgrade and recovery with a disposable profile; do not uninstall a real user's app to bypass a signing mismatch.

## Language and navigation

Settings offers System and 20 languages. The default resources are English,
with a matching catalog per language for connection and account screens,
library browsing and search, collections and podcasts, playback and downloads,
appearance and Android Auto labels. The app does not translate server-supplied
titles, artist and album names, artwork, or other library metadata.

Run `python3 scripts/check-android-locales.py` to check catalog and formatting
argument parity. Confirm several languages, one of them right-to-left, in the Android app and verify Android
Auto separately; packaging translated labels does not validate a head unit.
Large-catalog paging, artist detail and facets still need real-device
acceptance, even when the source and build checks pass.
