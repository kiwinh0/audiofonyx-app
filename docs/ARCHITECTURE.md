# AudioFonyx architecture

## Client boundaries

AudioFonyx Server is the only supported backend. The Android application owns presentation, local playback, downloads and device media controls; the server remains the source of truth for shared library data and authenticated user state. The API layer should account for differences between server versions without exposing provider selectors.

- **Phone:** Kotlin and Jetpack Compose, preserving the existing player and listening design.
- **Playback and car:** one Media3/ExoPlayer session for the phone, system media controls, and Android Auto. MediaLibraryService exposes the active account's browse and playable items.
- **Credentials and local state:** platform credential protection; use account-scoped metadata, queue, downloads and caches. Reject or isolate old provider state instead of converting its credentials or IDs.
- **Native boundary:** Android uses UniFFI to call the Rust client for the native Audiofonyx Server API. The active Rust workspace has five members; retired desktop and server adapters are not part of the build.

## Preserve the listening experience

Keep the existing navigation and expanded player. Maintain the queue and paused position across normal app and car reconnects without playing automatically. Treat playback controls and the now-playing display as views of the same session, including Bluetooth and background playback. Do not mix episodes with music queues or show unfinished transfers as playable offline copies.

The [roadmap](ROADMAP.md) defines migration and validation gates. Android runtime and head-unit acceptance are separate from implementation and native API tests.
