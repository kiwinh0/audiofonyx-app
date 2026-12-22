# Third-party notices: distribution review

AudioFonyx application source is licensed under MIT. Third-party components retain their original licenses. **This is not a final APK/AAB distribution notice.** The binary distribution review remains open. Historical source revisions in this document predate the public Android-only repository.

The input was the unsigned Android release APK from source `8d3ed4d`
(SHA-256 `c5564b2d4dab8de929ebb1961b056c20c6aad888ecf4cab8b97e049648c806d4`).
The audit worktree at `ab389eb` has the same locked Rust dependency graph.
The APK's package and linked components must be reconciled again against the
final signed APK or AAB. These records are distinct:

- [APK native and notice ZIP entries](docs/third-party/unsigned-apk-native-and-notice-entries.txt)
  establish what names were present, not the contents of every DEX/class or
  static archive. The corrected package contains exactly four ABI directories; each has the
  app FFI, JNA and AndroidX graphics libraries.
- [Android Gradle release package model](docs/third-party/android-release-package-model.txt)
  lists candidate resolved packages; optimization can change byte inclusion.
- [Four locked Android Cargo normal trees](docs/third-party/rust-android-normal-dependencies.txt)
  list packages and their own license metadata, not necessarily every linked
  byte. Proc-macros and host-only build tools are not automatically runtime
  components; review generated bindings and their output separately.

## Exact upstream sources and copied notices

- **Mozilla UniFFI 0.33.0:** UniFFI and UniFFI Core are marked MPL-2.0 in the
  locked crate metadata. Exact source packages:
  [uniffi 0.33.0](https://static.crates.io/crates/uniffi/uniffi-0.33.0.crate),
  [uniffi_core 0.33.0](https://static.crates.io/crates/uniffi_core/uniffi_core-0.33.0.crate).
  Upstream source revision for the release:
  [98a29231317036ab3c228a8e4c05b88e40d6e439](https://github.com/mozilla/uniffi-rs/tree/98a29231317036ab3c228a8e4c05b88e40d6e439).
  Keep a Modifications/Source record for covered files, including any patched or
  vendored copies, and make the matching covered source available to recipients.
  All six scanned UniFFI 0.33.0 crates lacking a local per-crate license file
  identify that same upstream revision in their Cargo release metadata
  (`uniffi`, `uniffi_core`, `uniffi_internal_macros`, `uniffi_macros`,
  `uniffi_meta` and `uniffi_pipeline`). The
  [verbatim workspace license](docs/third-party/uniffi-0.33.0-workspace-MPL-2.0.txt)
  comes from [that revision's root LICENSE](https://github.com/mozilla/uniffi-rs/blob/98a29231317036ab3c228a8e4c05b88e40d6e439/LICENSE).
  This fills the shared text gap, not the recipient source-availability check.
  Packages used only to build or generate bindings are not automatically
  shipped runtime libraries.
- **webpki-roots 1.0.12:** preserve the upstream
  [CDLA-Permissive-2.0 text](docs/third-party/webpki-roots-1.0.12-LICENSE.txt)
  with the distributed data.
- **ICU4X data (icu_normalizer_data and icu_properties_data 2.4.0):**
  [normalizer notice](docs/third-party/icu_normalizer_data-2.4.0-LICENSE.txt)
  and [properties notice](docs/third-party/icu_properties_data-2.4.0-LICENSE.txt)
  are verbatim from the corresponding locked crates. The locked crates
  [unicode-ident 1.0.27](docs/third-party/unicode-ident-1.0.27-LICENSE-UNICODE.txt)
  and [unicode-normalization 0.1.26](docs/third-party/unicode-normalization-0.1.26-LICENSE-UNICODE.txt)
  have distinct Unicode notices and additional license alternatives.
- **JNA 5.19.1:** keep the [original license notice](docs/third-party/jna-5.19.1-META-INF-LICENSE.txt)
  from the release AAR's nested classes.jar. It gives the choice of Apache-2.0
  or LGPL-2.1-or-later. This review bundle selects the explicitly offered
  [Apache-2.0 license](docs/third-party/Apache-2.0-LICENSE.txt) for JNA proper.
  This does not resolve separate notices for the native JNA components; verify
  their source and any included libffi notices. See [the exact Maven AAR and source listing](https://repo.maven.apache.org/maven2/net/java/dev/jna/jna/5.19.1/).

## Generate the offline notices review bundle

From the repository root, run:

```sh
python3 scripts/collect-android-notices.py --apk /path/to/candidate.apk --output /path/to/notices-review.zip
```

The collector reads the recorded locked candidate inventory, local Cargo
sources, exact cached Gradle binaries, and the supplied APK. It preserves the
original notice bytes, writes a deterministic ZIP plus a `REVIEW.txt`
report, and will not replace an existing ZIP. It does not fetch files, change
the APK, or run any of the archived binaries. Optional `--cargo-home` and
`--gradle-home` arguments select local caches.

The sample [cache gap report](docs/third-party/cached-notice-gaps.txt)
records 68 scanner misses, **not 68 absent required notices**. Six Rust misses
were the UniFFI per-crate files covered by the workspace text above. Of the 62
Maven misses, 29 exact files were not in the searched cache directory, and 33
cached archives contained neither a recognized license text nor a recognized
notice entry in the searched scope (including an AAR's nested `classes.jar`).
None of the 62 was classified as missing only a NOTICE: the scan records
artifact availability, not whether upstream has a NOTICE. Check the exact
upstream release or source for the required text and attribution where the
local binary lacks it. Apache-licensed material needs the applicable license
text; a NOTICE is required under Apache-2.0 only when the upstream distribution
includes one. Do not invent a NOTICE when upstream has none, and do not infer
that a package without embedded files has no license.

Before standalone APK/AAB distribution, resolve license/attribution for what is
actually included, check covered source availability and deliver the reviewed
texts alongside the download or in-app. The review ZIP is not automatically
embedded and does not clear the app for publication.

## Publication gate

- Match the final Gradle runtime and linked Rust graph to the archive and
  preserve all applicable license texts, copyright notices and source offers.
  Review native code/data, resources, fonts, icons, original asset provenance,
  generated bindings and artifacts with missing or ambiguous metadata.
- Confirm actual notice delivery to recipients, rather than assuming this
  repository document is bundled in a standalone download. Check APK/AAB
  notice entries and any release-side source bundle before distribution.
- Preserve original third-party attribution and applicable notices. The application license is MIT; unresolved binary components and notice packaging remain open.
