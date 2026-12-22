# Testing AudioFonyx

Historical development revisions cited below refer to the locally archived pre-publication history. They document earlier test runs, not released APKs or publicly accessible Git commits.

## Server-only candidate evidence

The active workspace passed its scope check, 29 Rust tests and strict Clippy. The native API contract probe passed against Audiofonyx Server. The transitional build reached the catalog after token login on an Android emulator; playback was not confirmed in that run.

The consolidated debug APK (code revision `8802574`) built successfully on the Mac. Package checks confirmed the application ID, debug signature, Android Auto media declaration and all four configured ABIs. The APK is 47,735,205 bytes, down from 60,606,653 bytes for the original dev.38 debug APK (21.2% smaller). SHA-256: `f91a23d3010239727fdb9e53a9866316b884eec51807a7528c99a5870d69299a`.

A clean Android emulator install of that APK passed native token login, artist/album/song browsing, and playback of a protected 20-second synthetic stream (HTTP 200). MediaSession reported `PLAYING` at 5,773 ms, with 19,999 ms buffered, normal speed, and no player error. This validates the client playback path, not physical audio output or vehicle integration.

The same pre-gate APK also passed switching between two saved synthetic accounts: the playing session stopped on switch. That result does not cover the later Media3 gate.

The rebuilt APK with the Media3 trusted-controller gate (code revision `79ca658`) passed `lintDebug`, `assembleDebug`, package identity, debug signature, and ABI checks. It is also 47,735,205 bytes. SHA-256: `52e352b04c5affdf289c12e3913046feb58ed9ebd5a07fe18eb3f707491003e9`. On a clean emulator the app's own controller connected after native token login and advanced playback from 0 to 2,707 to 5,950 ms using a protected HTTP 200 stream response.

A separate unprivileged Android MediaBrowser probe, installed under its own package and UID, received the connection-failed callback when it attempted to browse the gated app. The isolated emulator and disposable server were then stopped. Rerunning the account-switch check on the gated build, token revocation in the UI, physical-phone playback over HTTPS, and Android Auto in DHU and on a real head unit remain pending.

## Private-network HTTP candidate (dev.39)

The development APK passed all 30 locked Rust workspace tests, Android debug assembly and lint, the scope check, and ZIP/ABI inspection. SHA-256: `1765aac7612a1387d061802d82a4616902aa395b10edab502049fece2e129d31`. Package: `org.audiofonyx.app`, version code 39.

In the isolated Android emulator, the app discovered a disposable Audiofonyx server through the private emulator NAT address `10.0.2.2` before entering a token. Connection remained disabled until private-network consent was checked; token login and library browsing passed. The protected 20-second stream returned HTTP 200 (160,718 bytes) and MediaSession playback advanced from 0 to 2,732 to 5,931 ms. The server fixture also verified HTTP 206 and token revocation. No actual Tailscale network, physical handset, public HTTP endpoint, or live user server was tested. Rust boundary tests cover private IPv4, CGNAT and IPv6 unique-local ranges and reject public cleartext addresses and hostnames.

## Schema 30 client integration

The local app source at `3461822` passed 35 Rust workspace tests and ARM64
Android lint and debug assembly. The guarded native collections bridge was
checked. An Android runtime check against a real disposable schema 30 server
verified the private-network connection and renewed consent, separate podcast
and music browsing, and offline cache behavior. This is separate from tests
against a physical handset, car, or production server.

### Universal dev.40 debug APK

The final local source at `ae38ef3` passed 36 Rust workspace tests, Android
`assembleDebug` and lint. The local artifact
`dist/AudioFonyx-native-dev.40-debug.apk` is 39,406,957 bytes (SHA-256:
`e3fade834eb911f68292cd3a81c48e12f1371415ade94d2664b6daac668d96fb`).
Package inspection confirmed all four configured native ABIs and the same
debug signing certificate as the original dev.39 build.

An in-place emulator upgrade from the original dev.39 (SHA-256:
`1765aac7612a1387d061802d82a4616902aa395b10edab502049fece2e129d31`)
to an interim ARM64 dev.40 candidate (SHA-256:
`1a77b7d52789874cb986ece4f262faf6f7c355fa26e5bd023d8ed80c4383d828`)
preserved the saved profile and download. The downloaded track played offline
to 5.893 seconds. On the same emulator, `adb install -r` then installed
the exact final universal package over the interim build. The original dev.39
account and download still opened; offline playback reached 5.949 seconds with
the server stopped. Neither upgrade cleared app data. This was the sequential
dev.39 → interim dev.40 → final dev.40 path, not a physical-device test.

On beta 2, the app keeps playlist renaming and adding tracks available but
hides destructive playlist actions unless the server advertises support.
Server integration tests ran at `477052e`; the subsequent server commit
`7439de6` only changed profile UI wording and passed web verification. No
server or Android release was published for this audit.

Physical Android Auto, shared playback handoff, offline listening history
thresholds and automatic server URL alias migration are not verified here.
No iPhone or CarPlay test is implied.

## Confirmed address changes and app language

The local candidate at `70269b3` passed 36 locked Rust tests, including a
same-user/different-installation identity rejection, and Android universal debug
assembly and lint. On a disposable emulator with a real local Audiofonyx
server, an explicit change from the emulator's host NAT address to a reverse
loopback address on the same server kept one saved profile and its local
account, server and user identifiers, while replacing its credential reference.
The app language setting persisted Spanish as the Android per-app locale.
Neither test used a real phone, Android Auto head unit or production server.
The exact network conditions and offline download behavior after an address
change still need a separate device pass; this test checked that the local
scope ID remained unchanged.

## Schema 31 offline history and upgrade (dev.41)

The integrated `ae0a884` app passed locked Rust workspace tests, repository
scope checks, Android debug assembly and lint. The local universal
`AudioFonyx-native-dev.41-debug.apk` is 34,923,721 bytes and its SHA-256 is
`349594bb5e6497248f2ac53229abf93cea294d53b53d01410217623154f49468`.
Inspection confirmed `org.audiofonyx.app`, version code 41, all four configured
native ABIs and the same debug signing certificate as the delivered dev.40 APK.

On the dedicated API 36 emulator, the delivered dev.40 APK downloaded a
20-second synthetic track from a fresh schema 31 API fixture (`857b02f`).
Installing the exact dev.41 APK over it without clearing data preserved the
profile and download. A short playback did not record a listen. With the
origin temporarily unavailable, the downloaded track qualified and the event
was stored in the local outbox. The authenticated server identifier matched the
one attached to the event. In a separate request phase the server stored the
listen but the test proxy withheld its acknowledgement. After an app restart
and private-network consent, replay sent the identical event, received HTTP
200, and left exactly one history entry for the original account and zero for
the second synthetic account.

This did not test a physical phone, Android Auto, live token revocation in
the final UI, or a switch between two Android profiles. The native playback
quality options are unchanged; converted streams are not required here.

## Account and Media3 checks on the exact dev.41 APK

The delivered dev.41 universal debug APK (SHA-256
`349594bb5e6497248f2ac53229abf93cea294d53b53d01410217623154f49468`)
was run on an isolated API 36 emulator against a fresh server fixture from
`e93c10b`. Two synthetic accounts signed in. Switching saved accounts stopped
the old MediaSession and removed its track. A media ID obtained before the
switch no longer resolved after it. In a separate run, a synthetic token
played a protected track (HTTP 200); after server-side revocation, opening the
app and reconnecting rejected that token and did not reveal the former track.

An independent Media3 client could not browse without test-only controller
trust. Once trusted, it opened the library root and browsed its
folders, searched for the synthetic track, and started playback through the
media-session voice-query request. After a controller reconnect, the same
track was still playing at 1,718 ms, up from 1,613 ms. The trust grant applied
only to the disposable emulator and was removed after testing.

The APK declares Android Auto media support, but the emulator had no Android
Auto projection companion. The installed Desktop Head Unit did not project.
The Media3 checks therefore do not validate Google Assistant speech, the
real Android Auto interface, vehicle reconnect, or physical audio output.
Native Android still uses original streams; the optional converted stream is
not exposed as a seekable Android quality setting.

## Dev.42 upgrade, library filters and personal requests

The app source at `05e766b` passed locked Rust workspace tests, repository
scope checks, Android debug assembly and lint. The local universal
`AudioFonyx-native-dev.42-debug.apk` is 36,540,833 bytes, with SHA-256
`9cee915bff7d551e4ffd63e2f225db9cbc71415815c23d556959d21d9ccf456c`.
Inspection confirmed `org.audiofonyx.app`, version code 42, all four configured
native ABIs and the same debug signer as the delivered dev.41 APK.

On the dedicated API 36 emulator against a fresh server API fixture
(`95d959e`), installing the dev.42 APK in place over the delivered dev.41
preserved the scoped profile and its completed download. With two differently
tagged fixture tracks, the Rock filter selected the expected track, an
incompatible Rock/year combination showed no matches, and the correct year
restored it. The artist details page also opened that artist's songs. The
in-app language setting switched navigation from English to Spanish.

The same account saw a seeded declined request, submitted a new synthetic
request from the phone interface, and received the pending status. An
independent API read confirmed that new record. The account opened its seeded
personal notification and marked it read; a separate API read confirmed zero
unread items. The external catalog, a physical handset, the Android Auto
projection interface and Google Assistant speech were not used.

## Dev.43 handoff and optional seekable MP3

The Android source revision `aaea155` passed locked Rust workspace tests,
standalone Kotlin queue-occurrence and converted-response tests, repository
scope checks, debug assembly and Android lint. The local universal
`AudioFonyx-native-dev.43-debug.apk` is 37,911,703 bytes (SHA-256
`01d78dd22bcaedc4e6cfe37ede7ab54a24be2d77acae021ad4ef265843a7108d`).
Package inspection confirmed `org.audiofonyx.app` version code 43, all four
configured native ABIs and the same debug signer as the delivered dev.42 APK.

On the dedicated API 36 emulator, the exact dev.42 to dev.43 in-place upgrade
preserved the scoped profile and its completed download. With disposable server
`e232177`, copying a three-entry queue selected the third occurrence at
3,200 ms and left the actual Media3 player paused. After the user started it,
the explicit save command wrote a single new, paused destination revision with
the same occurrence while the local Media3 player kept advancing. The source
revision did not change. An earlier exact import integration check
(`9583b06`, server `40de363`) verified that a stale confirmation did not
create a destination. Trusted Media3 search/playback and controller reconnect
also passed that check; it was not real Android Auto projection.

A focused test of the exact final APK used Original before opt-in. After opting
into 96 kb/s seekable MP3 and starting a different, 160-second synthetic song,
Media3 sought beyond its prior buffer with a pinned If-Range validator, the
origin replied 206, and decoded playback advanced to 102,807 ms. A download
still requested the original representation. A first combined run did not
observe a converted Range request during an immediate same-track transition;
that sequence was not established by the focused pass. The nonzero seek
response unit check rejects stale HTTP 200 without splicing bytes; the actual
Debian stale-validator response was verified separately on the server. No
physical audio output or vehicle projection was tested.

### Follow-up on the delivered dev.43 Android APK

In a fresh emulator run against the same disposable server revision, the same
synthetic song was first played as Original, then explicitly selected again
after opting into the 96 kb/s profile. The test waited for the converted
response before seeking beyond the buffer. The client sent a pinned If-Range,
received HTTP 206 and played to 94,113 ms. This was an explicit replay;
automatic replacement of an already-playing item was not tested.

For a second, nonzero seek, the test proxy supplied a stale If-Range to the
real origin. It returned HTTP 200; Android rejected the response and did not
continue playback from the changed representation. The subsequent download
still used the original representation. These were observed on the dedicated
emulator, not on a physical phone, live server, or vehicle.

### Live quality switching on dev.44

The exact Android dev.44 debug build from `844b761` (SHA-256
`8ac6c82533d51eae6fc5aa19b84ae692efa60316f5b9ce19a21cba7e9fd321bc`)
passed assembly, lint, archive verification, and four-ABI inspection. On the
dedicated Android API 36 emulator, updating in place from the delivered dev.43
APK retained a saved synthetic account. The private HTTP connection required
renewed trust after restart as designed, not new credentials.

The disposable Go server at `e232177` provided a queue of three items in which
the first and third entries were the same song. Changing the inactive network
preference issued no converted music request. Setting the active network to
seekable MP3 at 96 kb/s switched the playing song without reselecting it: the
third occurrence and queue order stayed in place, the player stayed playing,
and progress advanced from 55,939 to 63,246 ms. The converted source returned
HTTP 206 for resumed playback. Changing the active network back to Original
while paused kept the third item paused at 64,040 ms (before: 63,964 ms).
A subsequent download with 96 kb/s selected still requested the full Original
representation (HTTP 200, no Range, 2,000,815 bytes versus 3,000,529 converted).

Two focused follow-up runs used the same APK and disposable server. A test
proxy held the converted one-byte range preflight while the Original source
continued playing. In the first run, a trusted Media3 controller stopped at
57,153 ms. After the proxy released the valid HTTP 206 response, the player
remained IDLE and silent at 57,153 ms, with the same third occurrence. No
converted media stream opened beyond the preflight request.

In the second run, the app switched to a different authenticated synthetic
account while the preflight was held. The old account's three-item queue was
cleared and playback became IDLE at zero. Releasing the valid HTTP 206
response did not reopen the former account's media or change the new account's
empty queue. The earlier stale-validator rejection was observed on dev.43 as
described above; it was not repeated on dev.44. No physical phone, vehicle or
production server was used.

## Historical evidence

The earlier dev.38 build recorded a Pixel 9a upgrade from dev.36, Android Auto Desktop Head Unit USB reconnect and paused-position recovery, airplane-mode playback of completed downloads, and equalizer behavior. These tests are evidence for the previous provider-based implementation only. The original reports remain in Git history. They do not validate the Audiofonyx Server-only client.

## Acceptance checks

Test the same APK for phone and car. Capture the source revision, APK version and ABI, server version, device/Android version, installation path, and pass/fail evidence.

| Area | Verify |
| --- | --- |
| Build and upgrade | Mac debug build, expected native ABIs where applicable, clean install, and in-place upgrade with matching signing identity |
| Connection | Valid credentials, bad or revoked credentials, server unreachable, acceptable TLS, and no leakage across accounts or servers |
| Library | Browse/search, pagination, empty or slow responses, artwork, favorites, playlists and history where supported |
| Playback | Real audio, background controls, seek, queue progression, network interruption, resume, and podcast isolation |
| Offline | Complete/partial downloads, failure recovery, process restart, and account-scoped browse and playback |
| Android Auto | Shared session, browse, voice search, reconnect, queue, audio interruptions, and account-switch isolation in DHU and on a real head unit |
| Accessibility | Touch targets, large text, screen-reader labels, and clear connection/error states |

Use a controlled server and synthetic media for repeatable test cases. Do not mark the project ready based only on a debug APK or mocked catalog.
