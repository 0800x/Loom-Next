# Loom Next source and dependency provenance review

**Scope:** source-only review against Loom Next `3f0bd17f00f566846e10fcdc97e891b4ddc480a2`, original Telegram baseline `4a0740dc2a41e53bbb563eee9dafdcf3999bb8d7`, original Loom Node 0.10.18 `0cc390fb33183b5c303e112efc2277dc07cd3a54` and 0.10.19 `f8e6fe326bc33d8ec6da04e8b7a6225cd6849825`. The latter two are protocol integration pins, not evidence that every server dependency is distributed in Android. The isolated LiveKit media candidate is not an enabled feature of the reviewed app. This inventory is not a license compatibility determination, final SBOM, or signed-release readiness certification.

## Evidence included

| Evidence | Scope and result |
|---|---|
| `source-provenance-baseline.json` | Complete immutable Git tree comparison: 119 selected tracked pointers, 28 gitlinks unchanged, 64 tracked static archives unchanged (16 for each architecture), 11 fonts unchanged, 46/46 original MLS source blobs unchanged. |
| `telegram-submodule-provenance.tsv` | Exact Gitlink/source/notice URLs and hashes. Root notices retrieved for 26/28; Boost.Regex has source-header declaration and canonical Boost license text. TinyLID source/model grant remains unresolved; widget-sandbox has third-party notices but unresolved own-project grant. |
| `native-prebuild-provenance.json` | Recorded native build recipes and historical commit/toolchain details. Existing archived bytes are not proof of rebuilding from current gitlinks. |
| `opaque-upstream-aar.json` | Exact tracked GSA verification AAR bytes and metadata; no matching source or license notice established. |
| `embedded-font-provenance.json` | Actual font metadata, copyrights and embedded license declarations where available; family name alone does not establish a grant. |
| `gradle-source-declarations.tsv` | 142 source declarations with files and line numbers. Not the variant-specific resolved dependency closure. |
| `mls-crate-provenance.tsv` | 185 registry crates verified against exact lock checksums; 189 locked packages incl. local/root packages, plus unused patched source separately recorded. Exact packaged notices retained, deduplicated by bytes. |
| `mls-upstream-notice-recovery.json` | Of 32 packages without explicit packaged notice texts, upstream pinned root texts recovered for 31. Four HPKE 0.8.0 components declare MPL-2.0 but upstream recovered Apache/MIT root text does not resolve that mismatch. r-efi declaration/authorship preserved, full texts unresolved. |
| `maven-artifact-provenance.json`, `maven-upstream-provenance.json` | Eight inspected artifact coordinates, exact downloaded checksums, POM declarations, embedded notices, immutable source pins and source-archive limits. |
| `webrtc-native-release-comparison.json` | Publisher's prefixed release AAR and Maven AAR actual four native ELF payloads byte-identical after filename rename. Wrapper source and native source pins, exact LICENSE/PATENTS/AUTHORS, and DEPS hash. Java packaging differs, native transitive notice closure not established. |
| `historical-arm64-preview-provenance.json` | Exact previously delivered preview APK hash and native library entries; not an APK built from this review's SHA. Only one notice-like ZIP filename observed; that filename scan cannot prove absence of embedded notices. |
| `nested-and-additional-notices.json` | Additional pinned QuickJS, Boost and r-efi evidence. |
| `source-provenance-notice-manifest.json` | Exact byte hashes of preserved source notice texts. These are provenance evidence, not a complete packaged notice bundle. |

## Upstream attribution and technical provenance

Preserve the existing Telegram root GPLv2 license text and original source headers (checked Java files explicitly say v2 or later); original Telegram repository and immutable baseline are both verified. Preserve original Loom copyright statement GPL-3.0-only and the exact license copied into the unchanged MLS and DTN source references. The existing root `THIRD_PARTY_NOTICES.md` incorrectly still says no imported Telegram or Loom operation code is present. Correct that stale statement in the actual repository, retain existing Bouncy Castle 1.87 and BIP39 attributions, and link this inventory; do not overwrite or replace original per-file copyright notices.

The tracked Telegram native archives have historical provenance limits: current gitlinks and static archive bytes match the fork baseline, but the recorded rust/twidget bundle references older code, the twidget historical commit resolves while the recorded Telegram client commit prefix does not, and recorded toolchains disagree between recipes and bundle metadata. FFmpeg configuration and native archive source/patch recipes exist, but no build-byte reproduction or complete linked-code attribution has been established. Root submodule notices do not automatically cover nested dependencies, local models, fonts or compiled native code. A runtime restriction on Telegram/Google services does not remove bundled dependencies from the distributed APK. The old ARM64 preview actually contains `libtmessages.49.so`, `libtwidget.so`, `liblanguage_id_l2c_jni.so`, and `libdatastore_shared_counter.so`.

Relocated WebRTC `io.github.webrtc-sdk:android-prefixed:150.7871.10`: wrapper commit `bb65bd8b5e8289b86cbbb322c9825d682caed918`, linked publisher native source `45da21b2e48019b9b7c4ef158e73aad7cfb7793e`; official release asset digest checked and actual native four-ABI payload equality verified. The published sources JAR is only a README saying source is not available; the actual upstream wrapper/source references and preserved notices supply materially stronger provenance. Do not equate this with reproducible native build or complete WebRTC DEPS closure. ARM64 and x86_64 inspected ELF LOAD alignments are 16 KiB.

LiveKit Android isolated candidate 2.32.0: exact source tag commit `bee577403934effc30326bc25a16ba57b8774c1e`; FFI Android 0.13.2: exact tag commit `7f3ddc08bda60e318d4acdd1625b0723ac6c009f`. Actual AAR/POM checksums and source LICENSE/NOTICE preserved. FFI Maven sources JAR contains Kotlin generated bindings, not Rust/C++ native implementation. Native byte reproduction is unverified and transitive JNA 5.19.1 artifact was not inspected. AudioSwitch exact pin and license are recorded. No claim that these candidate libraries are shipped in the currently reviewed app.

## Reproducible, source-only checks

At checkout, run:

```sh
python3 scripts/verify-source-provenance.py --repo . --inventory-root .
```

This checks immutable tracked pointers, original MLS blobs and preserved notice digests; no internet or build. Changed reviewed pointers require explicit review and updated inventory. The optional JSON fixture argument is for testing against a complete immutable repository tree; CI should inspect actual Git HEAD. The crate generator can independently recover notices offline from exact local Cargo package archives and paths; see its CLI options.

## Outstanding final-distribution gates

Before any signed alpha, capture the exact SHA and actual Gradle resolved dependency graph/SBOM for every shipping variant/ABI (including the unconditional upstream Google/ML/AndroidX/native pieces and conditional candidates actually enabled). Account for static-link and embedded asset closure, nested dependency licenses, model/font grants, native prebuild exact corresponding source/configuration/patches and current toolchains; explicitly resolve opaque AAR and HPKE/r-efi issues rather than inferring grants. Include exact retained notices and applicable corresponding-source material for the actual distribution; inspect the actual final APKs and release/source archives for presence and consistency. Review unresolved items and license obligations separately. This source-only inventory does not waive any of those gates.
