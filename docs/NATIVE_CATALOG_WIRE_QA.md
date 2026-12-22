# Native catalog and account operations: real HTTP verification

This was a loopback-only run with synthetic accounts and a generated audio
fixture. The harness called the exported Rust `AudiofonyxCore` and
`FfiAudiofonyxCatalog` entry points used by UniFFI. It did not use an Android
emulator, the Kotlin bindings, or a production installation.

| Component | Source revision |
| --- | --- |
| App with the community FFI | `771b46bda9bbcdebfb616e0e4b204bd14a8d22f7` |
| Integrated Go server under test | `95d959eda6c5382920d9d0e1d9021fe875c4b5ea` |
| Go beta 2 behavior baseline | `c4226e79c1a8d8e560933e41a0b59a19812bd4aa` |

The beta 2 baseline was a local build from the listed revision, not the
official signed release artifact. Both processes used separate fresh
temporary databases and loopback ports. No external catalog or provider was
contacted. External chart/search shape, stale and partial flags, and artwork
validation are covered independently by HTTP fixture tests, not by this run.

## Reproduction and observed results

1. Start each server with a fresh data directory. Create one administrator and
   two listener accounts over the normal setup and login APIs. Mint scoped
   media tokens on the integrated server and ordinary legacy tokens on the
   baseline. Connect the FFI with the confirmed server and account identity.
2. Submit a synthetic metadata-only music request as the first listener via
   FFI. Its own list contained the pending request; the second listener's
   list and feed were empty. The old FFI catalog was rejected after the account
   switched. On the integrated server, an administrator's scoped media token
   did not receive the global alert or pending count; the same administrator's
   authenticated browser session showed the alert and a count of one.
3. Reject the request through the administrator's browser HTTP session. The
   first listener's FFI saw the rejected request and one unread notification.
   A mark-read request through the second listener did not affect the owner's
   receipt. The owner's mark-read changed that notification to read and the
   unread count to zero. This also passed on the beta 2 baseline.
4. On the integrated server, index a generated two-second FLAC and store an
   active source-device queue with two occurrences of that track, at 1.2
   seconds. Use FFI to discover the source, resolve the native track identity,
   and read an empty target before explicitly copying with both revisions.
   The target preserved both occurrences, the track ID and position, and had
   no now-playing track. The original source was still marked playing at its
   previous revision, and the local Rust player queue was still empty. A repeat
   using the stale target revision returned a different result (conflict), and
   neither target state nor source revision changed. The other listener saw
   no devices and its target remained empty.
5. The beta 2 baseline returned 404 for the device capability endpoint and
   405 for queue reads. The FFI surfaced both as unavailable, did not populate
   the local queue, and did not attempt an unsupported write.

This run verifies the Rust-to-Go wire contract through the native FFI object.
It does not replace Android UI, Media3, physical Android Auto, live provider
availability, or external artwork-loader testing.
