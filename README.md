<div align="center">

<img src="assets/brand/loom-next-readme-512.png" width="120" alt="Loom Next logo">

# Loom Next

**A native Android client for the independent Loom messaging network, built on the genuine Telegram Android codebase.**

[Original Loom](https://github.com/0800x/Loom) · [Approved motion artwork](assets/brand/loom-next-motion-concept.gif) · [Build guide](#build-from-source) · [Development status](#development-status) · [Architecture](#architecture) · [Security](#security) · [Actions](https://github.com/0800x/Loom-Next/actions)

**Pre-alpha engineering preview · Official 0.0.1-alpha not published**

</div>

Loom Next brings the familiar navigation, conversation screens, message cells and native Android UI of Telegram to the [Loom network](https://github.com/0800x/Loom). It replaces Telegram's account, identity, network and messaging paths with Loom's own verified Node protocol, encrypted device custody and transport. It is not a Telegram API client, a Telegram relay, or an independent mock UI styled to resemble Telegram.

The goal is a genuine, responsive Android client that can communicate with independently operated Loom Nodes, including the original Loom implementation. The project is still in engineering acceptance: familiar UI and working protocol components do not mean every upstream Telegram feature or every original Loom feature is supported.

## Development status

**There is no supported public alpha APK yet.** The first genuine ARM64 debug preview established actual launcher, dialogs, chat, encrypted direct-text roundtrip and restart behavior against a disposable original Node. That historical preview did not meet the later visual-parity acceptance requirements. It is evidence of an early vertical slice, not the current release or a recommended download.

The active application is the actual upstream **TMessagesProj_AppStandalone** module. The older separate app under **loom-android/app** is retained as a backend regression/test adapter only and must not be distributed as the genuine port.

### What is in the source today

| Area | Scope | Status |
| --- | --- | --- |
| Native application | Original Telegram Launcher, LoginActivity, drawer, ActionBar, DialogsActivity/DialogsAdapter, ChatActivity/ChatActivityAdapter, message cells, composer, contacts, settings and profile presentation. | Genuine upstream UI is the active target; current complete Android/visual gate required. |
| Identity and onboarding | Pinned Loom Node, signed discovery/challenge, device enrolment and restart, local recovery phrase, explicit Backup Later and later recovery export. | Shared backend verified; genuine setup/account interaction must pass current exact-SHA device gate. |
| Direct conversations | Verified same-home-Node identity/device bundles, authenticated Direct-v1 text, encrypted local history, durable queue and receipts; reply, local Unicode emoji, text-only forward, authenticated reactions/edit/delete. | Native source integrated; real protocol tests and separate genuine UI acceptance are not interchangeable. |
| Attachments and playback | Original Loom encrypted content/media wire: files, static photos, voice, music and regular authenticated MP4; genuine native attachment/composer/viewer paths. | Protocol/codec implementations and regression tests; feature-specific Android runtime acceptance still required. |
| Location | Explicit foreground GPS permission and fresh measured static location, private incoming viewer, explicit external Maps handoff. | Native static location candidate in main source; live-location journal is isolated, not active sending. |
| Private notifications & appearance | Opt-in generic foreground direct-message notification, no message/peer data exposed to Android notification content; durable local wallpaper selection. | Source integrated; separate actual OS permission, private notification and wallpaper UI acceptance required. No push/background stay-connected claim. |
| Profile and organization | Own display-name API/UI; original public-avatar wire and encrypted local folder/pin/mute/archive/manual-unread backend. | Public-avatar protocol and organization backend are engineering integrations; do not infer a complete avatar picker, native folder UI activation or server-side contacts directory. |
| Groups | Original MLS/OpenMLS engine, key custody, membership and genuine Telegram group screen candidates. | Explicit internal **loomGroupsCandidate** only; not a default/public release feature. |
| Direct audio calls | Original signed signalling, relocated native WebRTC and genuine original VoIP window/consent. | Explicit internal **loomCallsCandidate** only; not default. No general video-call or production media claim. |
| System app lock | Device credential/system biometric candidate and proven drain boundaries. | Explicit isolated **loomAppLockCandidate** only; not combined with calls/groups and not default. |
| Federation, DTN, live location and conference media | Original protocol tests and independently scoped implementations: constrained federated text, native radio bearers/DTN custody, durable foreground live-location liability, MLS conference admission and synthetic SFU media fixtures. | Engineering/isolated gates, not a feature-complete default client. No automatic radio transport, final DTN delivery, group microphone/playout, or production group conference claim. |

The [engineering progress log](PROGRESS.md) and [roadmap](ROADMAP.md) contain the detailed feature-by-feature evidence and outstanding acceptance requirements.

### Verified compatibility and CI evidence

Compatibility is tested against exact original Loom server revisions, not a guessed REST API or Telegram gateway:

| Loom Node | Immutable source revision |
| --- | --- |
| 0.10.18 | [0cc390fb33183b5c303e112efc2277dc07cd3a54](https://github.com/0800x/Loom/tree/0cc390fb33183b5c303e112efc2277dc07cd3a54) |
| 0.10.19 | [f8e6fe326bc33d8ec6da04e8b7a6225cd6849825](https://github.com/0800x/Loom/tree/f8e6fe326bc33d8ec6da04e8b7a6225cd6849825) |

The shared native backend has real disposable original-Node tests, Android Keystore/custody tests, and exact original wire/codec interoperability fixtures. This is not a claim that the entire Flutter app, all versions of Loom, federation, or every feature combination has been tested.

Evidence checked at source snapshot [aa1e153](https://github.com/0800x/Loom-Next/commit/aa1e15353dd8a6f9c6893c45f46e07202ddaa2c6):

| Gate | Exact evidence |
| --- | --- |
| Shared development checks | [Passed](https://github.com/0800x/Loom-Next/actions/runs/52216552626) |
| Real original Node matrix | [Both 0.10.18 and 0.10.19 passed](https://github.com/0800x/Loom-Next/actions/runs/52216552683) |
| Android device custody | [Passed](https://github.com/0800x/Loom-Next/actions/runs/52216552788) |
| Genuine Telegram application, full and internal smoke | [Current acceptance run](https://github.com/0800x/Loom-Next/actions/runs/52216552682); both actual variants reached genuine setup, recovery, contacts/peer pin, original emoji selection, encrypted direct text and reply. Both stopped at the offscreen File-tab matcher before attachment transfer; full acceptance not passed. |

For newer revisions, inspect [GitHub Actions](https://github.com/0800x/Loom-Next/actions). A successful shared/backend job cannot substitute for successful genuine Android, feature, visual or official release gates. The historical direct-text preview's [full runtime evidence](https://github.com/0800x/Loom-Next/actions/runs/52160881741) is tied to [48551217](https://github.com/0800x/Loom-Next/commit/48551217644ff3acf1445fd488808c2c88a3ce74), not the active source.

## Brand and gallery

The approved mark uses blue (#2493DD), two interwoven white strands and four nodes. The linked motion artwork is the approved logo concept, **not an app screenshot**. Loom-owned launcher/adaptive/monochrome assets and a native bounded onboarding renderer implement that design; reduced motion uses the static mark. Original Telegram assets remain intact. Actual new-brand runtime and visual acceptance remain required.

No verified current gallery has been published. A future gallery will use the actual successful genuine Android acceptance artifact only: setup, empty account form, contacts, dialogs, chat, drawer and settings, from the exact tested commit/run and device/locale. Each PNG will be accompanied by its real runtime metadata and SHA-256, with the device/API, locale and source revision recorded. We will not substitute mockups, generated screens, blank placeholders, failed-run captures or screenshots containing credentials, recovery words or personal accounts.

See the [visual evidence specification](docs/TELEGRAM-VISUAL-EVIDENCE.md) for what the actual test captures and validates.

## Installation and Node setup

Loom Next requires **Android 7.0 (API 24) or newer**. The project builds 64-bit ARM (arm64-v8a) and x86_64; the intended downloadable debug preview is ARM64-v8a only. There is no 32-bit or separate physical ARM64 runtime coverage claim. The internal x86_64 smoke artifact is not a release download.

1. Run or obtain access to a compatible Loom Node using the [original Loom deployment instructions](https://github.com/0800x/Loom). Prefer an independently administered HTTPS Node; the Android client does not bundle a server.
2. Use only a verified exact-commit build linked by the maintainers after successful genuine runtime acceptance, or build your own development APK below. Check the SHA-256 and signing certificate against that build's evidence. Do not install a historical, unsigned, or unverified artifact as a release.
3. Open the client, enter the Node's HTTPS address, verify discovery and compare its public fingerprint through a separate trusted channel before confirming. Node registration/approval depends on the selected server's policy.
4. Create or recover a Loom account and complete device registration. Recovery words are generated and handled locally. Saving them may be deferred, but losing all local identity custody without a backup can mean permanent loss of account access. Back them up privately when possible.
5. Find the peer by their actual Loom address and verify their identity fingerprint independently before pinning. Similar display names, a public avatar or a successful lookup do not establish trust.

The preview uses a runner-local **Android debug signature**; it is not the future stable release signing identity. An update signed by a different key may be refused by Android. Do not uninstall or clear an existing app with important local data merely to bypass a signature mismatch. The official package is separate from preview/candidate packages.

## Build from source

### Requirements

- Git with recursive submodule support.
- JDK 17 and the repository's Gradle wrapper.
- Android SDK command-line tools, platform **android-36**, build-tools **36.0.0**.
- Android NDK **27.2.12479018** and CMake **3.22.1**.
- Sufficient disk and memory for the original Telegram native dependencies. The genuine native build is substantially larger than a small standalone Android application.
- Node.js **24.24.0** and a disposable pinned original Loom checkout only for the integration test harness, not for compiling the Android app.

Examples below use a Bash-compatible shell. On Windows, use the corresponding SDK tools and gradlew.bat.

### 1. Clone the actual project and its pinned dependencies

~~~sh
git clone --branch develop --recurse-submodules https://github.com/0800x/Loom-Next.git
cd Loom-Next
git submodule sync --recursive
git submodule update --init --recursive
~~~

Preserve the committed gitlinks and their upstream configuration; do not float native dependency revisions or force intentionally skipped upstream test-only submodules. For reproducible diagnosis, checkout the exact commit under review rather than assuming a moving branch is identical.

### 2. Install the exact SDK tools

~~~sh
"${ANDROID_HOME}/cmdline-tools/latest/bin/sdkmanager" \
  "platforms;android-36" "build-tools;36.0.0" \
  "ndk;27.2.12479018" "cmake;3.22.1"
~~~

Set ANDROID_HOME to your installed Android SDK and use your local SDK licence setup.

### 3. Build the actual Telegram-derived Loom development APK

~~~sh
./gradlew \
  -PloomNative=true \
  -PloomGroupsCandidate=false \
  -PloomCallsCandidate=false \
  -PloomAppLockCandidate=false \
  -PloomEmulatorOnly=false \
  :TMessagesProj_AppStandalone:assembleAfatDebug
~~~

The output is under **TMessagesProj_AppStandalone/build/outputs/apk/afat/debug/**. It is the genuine preview package, **io.loom.next.telegrampreview**, version **0.0.1-alpha-telegram-preview**. Inspect the built APK and its debug signature before installing on a disposable device. Local compilation does not establish current runtime acceptance. A build without -PloomNative=true is the preserved original upstream mode, not the Loom client.

For the internal real emulator test APK, also build :TMessagesProj_AppStandalone:assembleAfatDebugAndroidTest. The hosted acceptance harness provisions the original Node, disposable TLS, fresh rooted x86_64 API35 emulator and exact network guard. See [genuine acceptance](docs/TELEGRAM-NATIVE-ACCEPTANCE.md) and [real Node integration](docs/REAL-NODE-INTEGRATION.md) for the actual test entries and setup. Do not run these destructive disposable-emulator setup scripts against a personal phone or production server.

Optional compiler caching remains disabled by default; exact source/toolchain identity and strict cache eligibility are independently documented in [native compiler cache](docs/TELEGRAM-NATIVE-COMPILER-CACHE.md).

### Engineering variants

| Variant | Build flags / identity |
| --- | --- |
| Genuine default development preview | loomNative=true · io.loom.next.telegrampreview |
| Internal rapid emulator gate | loomNative=true, loomEmulatorOnly=true · x86_64 only |
| Internal MLS group candidate | loomNative=true, loomGroupsCandidate=true · original pinned Rust/OpenMLS JNI build required |
| Internal direct call candidate | loomNative=true, loomCallsCandidate=true · isolated relocated WebRTC and io.loom.next.callscandidate |
| Internal system app-lock candidate | loomNative=true, loomAppLockCandidate=true · io.loom.next.lockcandidate; incompatible with group/call candidates |
| Official future alpha | Genuine afatRelease without candidates · io.loom.next · version 0.0.1-alpha, versionCode 39; unsigned pipeline inactive pending release gates |

The group/call candidates cannot be promoted just by adding flags to a public release build. Their integrated [combined acceptance design](docs/COMBINED-GENUINE-CANDIDATE.md) is inactive. Follow the actual documented candidate workflows; do not attempt unsupported feature combinations.

## Architecture

~~~text
Android: genuine Telegram-derived application
  TMessagesProj_AppStandalone + TMessagesProj
      LaunchActivity / ActionBarLayout / original native fragments
                 |
      Loom-specific presentation / lifecycle adapter
                 |
  loom-android/session-core
      AccountEnrollment · ChatApi · LoomMessengerCoordinator
      EncryptedChatStore · KeystoreVault · content/media projections
                 |
  node-identity · node-transport · device-auth
      Signed Node discovery & challenge · signed device requests
      Identity/device verification · original Direct-v1 envelopes
                 |
          user-confirmed Loom Node (HTTPS)
~~~

The original Telegram classes and resources supply the UI and navigation. Loom's adapter supplies actual immutable conversation/message state from the independent backend rather than Telegram objects or mock messages. Numeric presentation IDs are UI-only; they do not become Loom conversation or identity IDs.

Core modules and engineering dependencies:

| Path | Responsibility |
| --- | --- |
| TMessagesProj, TMessagesProj_AppStandalone | Actual upstream Java/native UI, resources, app entrypoint and genuine Loom source variant. |
| loom-android/session-core | Account/device state, signed transport integration, encrypted local records, actual UI coordinator and safe content projections. |
| loom-android/node-identity, node-transport, device-auth | Discovery verification, cryptographic identity, request signing and original encrypted direct-message protocol. |
| loom-android/group-session, mls-native and native/loom_mls | Isolated native group protocol and exact original OpenMLS custody/JNI. |
| loom-android/call-signaling, rtc-direct, group-media | Isolated original signalling and native media candidates. No Telegram VoIP fallback. |
| loom-android/dtn-* | Isolated DTN original wire, protected custody, bearer and reconciliation work. |
| loom-android/app | Historical independent UI retained only for shared backend regression tests. |
| scripts, .github/workflows | Exact-source build, original disposable Node tests, APK structural/native verification and real Android instrumentation. |

See [Architecture](ARCHITECTURE.md), [native MLS](docs/MLS-NATIVE-INTEGRATION.md), [attachment transport](docs/FILE-ATTACHMENT-TRANSPORT.md), [direct RTC](docs/DIRECT-RTC-NATIVE.md), [DTN wire](docs/DTN-WIRE-INTEROPERABILITY.md), [local organization](docs/LOCAL-CONVERSATION-ORGANIZATION.md), and [session ownership](docs/SESSION-OWNERSHIP-AUDIT.md).

## Security

Loom Next follows the original Loom protocol and a deliberately narrow default network surface. It is not a fully audited production messenger.

- **Node trust:** signed discovery and fresh cryptographic challenges identify the chosen Node, with explicit fingerprint confirmation and normal platform TLS validation. This is not TLS certificate pinning or proof of the operator's real-world identity. Never bypass an unexpected key or TLS warning.
- **Peer trust:** independently verify and pin the peer identity and active device bundles. Key changes and unresolved authorization fail closed. Display names or public avatar data do not establish identity.
- **Direct encryption:** original Direct-v1 uses per-active-recipient/self-device sealed boxes with ephemeral X25519, HKDF-SHA256, AES-256-GCM and Ed25519 sender signatures over canonical JSON. It is **not a ratchet** and does not provide forward secrecy/post-compromise security against compromise of a recipient's long-term X25519 key.
- **Device authorization and durability:** requests are signed over their method, path/query, body hash, timestamp, nonce, device identifier and credential hash. Atomically retained envelope/client IDs support exact retry; changed device sets do not silently re-encrypt an old ID. Authenticated incoming state/deduplication persists before acknowledgement.
- **Local custody:** account/device secrets and local chat state use independent Android Keystore AES-GCM keys and no-backup storage. Recovery words remain local; passwords are not persisted. Sensitive screens are protected. Storage is bounded, and unavailable/full/corrupt state must fail visibly rather than silently discard or overwrite data. Managed-runtime memory wiping is best effort.
- **Network isolation:** the Loom startup/manifest guards deny Telegram account/MTProto initialization, remove original push paths and known upstream credential material, disable cleartext and backup, and expose the genuine launcher. The disposable device gate enforces exact app-UID and guest egress policy with pinned isolated Node access; no production traffic or Telegram fallback. Observed test counters are not a formal proof about every lifecycle path or system-resolver IPC.
- **Privacy:** static location requires explicit foreground permission and measured fix. No automatic map/geocoder disclosure. Foreground notifications are opt-in and generic, not push, inline reply, or background sync. No secret screenshots or logs.

Current limitations include foreground-scoped/default direct messaging, bounded encrypted local custody, incomplete multi-device/recovery/session edge coverage and remaining genuine UI acceptance. Full Telegram protocol parity, background availability, generalized contact discovery, sticker/GIF services, arbitrary media federation and complete native group/call/DTN feature activation are not shipped. The [group media security audit](docs/GROUP-MEDIA-CAPTURE-BARRIER-AUDIT.md) documents a concrete stock WebRTC cryptor disabled/pass-through barrier: real user group microphone and audible playout remain disabled. Do not infer safety from a synthetic PCM test.

See [Security and limitations](SECURITY.md), [session ownership](docs/SESSION-OWNERSHIP-AUDIT.md), [private foreground notifications](docs/FOREGROUND-PRIVATE-NOTIFICATIONS.md) and [runtime dependency evidence](docs/GENUINE-RUNTIME-DEPENDENCY-EVIDENCE.md). Report suspected security issues privately to the maintainers. Never commit production credentials, recovery phrases, bearer tokens or signing keys.

## CI, releases and verification

The [genuine Telegram acceptance workflow](.github/workflows/loom-next-telegram-native.yml) and [reusable build](.github/workflows/loom-next-telegram-build.yml) run the actual upstream module. The full acceptance path must independently establish:

1. Exact source/submodule and toolchain identity, genuine Java/native build and APK structure/DEX.
2. Actual launcher and fragment use, explicit trust/recovery flow and live original Node encrypted bidirectional traffic.
3. Application-owned and guest egress restrictions and absence of forbidden original credentials/components.
4. Actual restart/persistence and supported feature-specific tests, not only protocol fixtures.
5. Seven real safe visual roles, correlated PNG hashes/runtime geometry and independent review.
6. ARM64-derived payload equivalence, matching ephemeral debug signer and ABI/alignment/checksum validation.

A legacy/shared backend success, x86-only smoke, source compile, synthetic image fixture or candidate-only success is not a distributable full-gate pass.

### Official 0.0.1-alpha

The official target is **io.loom.next**, version **0.0.1-alpha** (versionCode **39**), from the genuine non-debuggable afatRelease variant. The [unsigned workflow](.github/workflows/loom-next-alpha-release.yml) is inactive and has no publishing trigger. Candidate engines and the rejected standalone app cannot satisfy release acceptance.

Official release still requires actual exact-SHA release build/runtime acceptance, complete dependency/notice/source closure, secure private artifact custody, and the dedicated protected **loom-next-release-signing** environment with a stable signing certificate. No official signing material is stored in this repository. A runner-local preview debug key or original upstream key is not a release signing identity. See [official release and signing requirements](docs/OFFICIAL-ALPHA-SIGNING-AND-ACCEPTANCE.md). Do not create a public release tag or upload an unsigned APK to bypass these gates.

## Licence and source provenance

Loom Next is based on [Telegram Android](https://github.com/TelegramMessenger/Telegram), with the original immutable upstream baseline [4a0740dc2a41e53bbb563eee9dafdcf3999bb8d7](https://github.com/TelegramMessenger/Telegram/tree/4a0740dc2a41e53bbb563eee9dafdcf3999bb8d7). The original Loom repository and pinned server source are separate and unchanged.

The [upstream root licence](LICENSE) and original source headers are preserved. Reused Loom/OpenMLS components and native dependencies retain their respective notices and SPDX terms; see [upstream policy](UPSTREAM.md), [third-party notices](THIRD_PARTY_NOTICES.md) and the [source-provenance inventory](docs/SOURCE_PROVENANCE.md). The inventory records exact gitlinks, native archive pointers, original MLS blobs, Maven/native provenance and recovered notice texts, with unresolved model/font, native corresponding-source and dependency questions explicitly identified. Source-only provenance and a resolved dependency graph are not a finding of complete APK attribution, legal compatibility or distribution clearance. A complete review of the actual final signed APK and corresponding source/notice contents is an independent release gate.

Loom Next is an independent project. It does not imply affiliation with or endorsement by Telegram.

## Contributing

Development is on **develop**; preserve the pinned upstream baseline on **master** and **upstream**. Review changes in an isolated branch and keep upstream updates deliberate. Do not overwrite or rewrite the original Loom or Telegram history.

For fixes, attach the exact commit, actual variant, device/API/ABI, reproduction, redacted failure and matching CI evidence. Prefer small reviewable changes and real end-to-end tests. A feature should be hidden or clearly unavailable until the actual backend, native UI and lifecycle have been verified together. Avoid screenshots, logs or issue attachments containing private account information, identities, recovery words, access tokens or signing keys.

[Architecture](ARCHITECTURE.md) · [Roadmap](ROADMAP.md) · [Progress](PROGRESS.md) · [Issues](https://github.com/0800x/Loom-Next/issues)
