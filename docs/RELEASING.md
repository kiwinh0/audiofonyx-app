# Releasing

Pushing a version tag publishes it. `scripts/release.sh` is what pushes the tag:

```sh
./scripts/release.sh beta --dry-run
./scripts/release.sh beta
```

`stable` does the same for a stable version and asks for confirmation first.

## Before a release

Write `RELEASE_NOTES_<tag>.md`, with the title in bold on the first line, and
commit it. The script refuses a tree with uncommitted changes. For a stable
version, update [the changelog](CHANGELOG.md) as well.

## The command

- **Version.** Tags are `vX.Y.Z` or `vX.Y.Z-beta.N`. The script takes the next one
  from the existing tags, or starts from the version in `Cargo.toml` when there is
  none. Give `X.Y.Z` to choose another number. `X` goes up to 209, `Y` and `Z` up
  to 99, and `N` up to 998.
- **Checks.** Static checks, Clippy and the Rust tests, Android lint, a debug APK
  and the translation catalogs. They need the [build toolchain](BUILD.md), with the
  `rustfmt` and `clippy` components, on this
  machine. `--skip-checks` leaves them out.
- **Publishing.** It tags, pushes `main` and then the tag, and removes the notes
  from the branch. The tag keeps them.

## Version code

The release build receives `-PreleaseVersion` and computes the Android version
code as `X * 10000000 + Y * 100000 + Z * 1000 + N`, where a stable version counts
as `N = 999`. So `0.1.0-beta.1` is 100001 and `0.1.0` is 100999. Without the
property, the build keeps the development version in `android/app/build.gradle.kts`.

## What GitHub does

1. **Build**: checks the tag, that it is on `main` and that it has notes, then
   builds the unsigned APK and collects the third-party notices.
2. **Sign**: signs the APK with the key in the `release-signing` environment and
   checks the signature, application ID, version and the four ABIs.
3. **Publish**: creates a draft release with the APK, `third-party-notices.zip` and
   `SHA256SUMS`, and publishes it once all three are uploaded. A beta is a
   prerelease.

A published version is never replaced and a tag is never moved. If a run fails,
use *Re-run failed jobs*; if the fix needs a commit, release the next number.

The [third-party notices](../THIRD_PARTY_NOTICES.md) still have open review items.
The collected archive records them; it is not a clearance.

## Set up signing, once

Every release must be signed with the same key. **If the keystore or its password
is lost, installed apps can no longer be upgraded**: users would have to uninstall
and lose their saved accounts and downloads. Back both up, in two places.

1. Create the keystore outside the checkout. `keytool` asks for the password and
   the name on the certificate:

   ```sh
   keytool -genkeypair -v -storetype PKCS12 -keystore ~/audiofonyx-release.p12 \
     -alias audiofonyx -keyalg RSA -keysize 4096 -validity 10000
   ```

   The alias must be `audiofonyx`. A PKCS12 keystore uses one password for the
   store and the key.

2. In the repository settings on GitHub, create the environment `release-signing`.
   Under *Deployment branches and tags*, choose selected branches and tags and add
   the tag rule `v*`. With a required reviewer, every release waits for that
   approval before it is signed.

3. Add two secrets to that environment:

   - `ANDROID_KEYSTORE_PASSWORD`: the password.
   - `ANDROID_KEYSTORE_BASE64`: the keystore in Base64. With the GitHub CLI:

     ```sh
     base64 -w0 ~/audiofonyx-release.p12 |
       gh secret set ANDROID_KEYSTORE_BASE64 --env release-signing --repo kiwinh0/audiofonyx-app
     ```

     On macOS, use `base64 -i ~/audiofonyx-release.p12` instead of `base64 -w0`.
