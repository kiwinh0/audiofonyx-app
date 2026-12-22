# Discovery and account operations

The Android app uses the authenticated, account-scoped `FfiAudiofonyxCatalog`
object. Open it from the selected account's secure credential store. Do not
reuse it after switching accounts: each operation verifies the scope before
and after the request. New calls do not change the existing transport policy,
issue credentials or enable redirects.

## Discover and native tracks

- `discover(limit)` returns external charts and optional local membership
  sets. Unknown membership is not absence. The IDs in the charts and the
  membership sets are provider IDs; they are not native playback or album IDs.
- `searchCatalog(query, limit)` queries the external catalog through the
  AudioFonyx server. `partial` and `stale` are category names (`tracks`,
  `albums`, `artists`), not separate errors for the native library.
- Use ordinary catalog library methods for local playback/search. Use
  `trackById(trackId)` for known native IDs, including podcasts when the
  server supports exact track lookup. Do not infer native IDs from Discover.
- `artworkUrl` is an optional HTTPS image on the provider CDN. Load it using
  an unauthenticated image client (never send the AudioFonyx bearer, cookies
  or private request headers); do not follow redirects to arbitrary origins.
  No external previews are exposed as playable AudioFonyx tracks.

## Requests and notifications

- `musicRequests(limit)` exposes only requests owned by the active account.
  There is no Android administrator approval or acquisition interface here.
  On the legacy server an admin's result may be a bounded inbox that the
  adapter filters; it is not a complete paginated personal history.
- `createMusicRequest(title, artist, album, durationMs)` submits metadata
  for review, not a download. It cannot submit a source URL or approve a
  request. Do not retry a write automatically after an uncertain response.
- `notifications(before, limit)` returns the feed, unread count and optional
  `nextCursor`. Use the cursor as the next request's `before`. An optional
  `albumId` is a validated native reference; do not take a navigation
  destination from a URL supplied by the feed.
- `markNotificationRead(id)` only marks one selected visible event. Scoped
  media tokens on the updated server can see and mark personal notifications,
  even for administrator accounts; they do not get the administrator-wide
  inbox. Legacy credentials follow the server's existing visibility rules.
- A permission failure is not an empty list. No feature request is necessary
  when entering Home; the server does not expose a shared capability probe.

## Optional paused device resume

Load `playbackDevices()` first. Only offer copy with `copySupported`.
Select the source, read the current local target with `deviceQueue(deviceId)`,
and require explicit confirmation before `copyDeviceQueue`. Pass both
revisions, including the actual target revision (zero only for an absent
target). If the result is `Conflict`, reload and ask before trying again.
Never silently retry; devices or tracks may have changed.

A successful copy is a **paused server-side snapshot**: it never starts the
Android player, stops the source device, or changes the local Media3 queue.
Clients may separately resolve exact track IDs and show the result or set a
local paused queue after checking the active account and local queue state.
Preserve repeated occurrences and keep playback an explicit action.

Beta 2 already exposes the external catalog, requests and notification
routes with its existing token rules. Its native API does not provide
cross-device copy or direct track lookup; do not offer those actions unless
the server actually supports them.
