# Loom Next

<img src="assets/brand/loom-next-readme-512.png" width="120" alt="Loom Next original logo">

Native Android client for the independent [Loom network](https://github.com/0800x/Loom). It uses selected Telegram Android-native UI components and implements Loom's own identity, authentication, direct encrypted-message protocol and server API. Telegram branding, accounts, servers and transport are not used.

## First alpha

The candidate version is **0.0.1-alpha** (`io.loom.next`). It is distinct from the original Loom Flutter application (`app.loom.messenger`) and the earlier internal metadata probe (`io.loom.next.bootstrap`). No existing installation is replaced. Internal debug **Loom Preview** uses a separate package `io.loom.next.preview`, version `0.0.1-alpha-preview`, and the Android debug certificate; it is not the signed alpha or an upgrade path to it.

| Feature | Candidate state |
|---|---|
| Signed node discovery and explicit identity pin | implemented; tested |
| Account registration/recovery, approval and device enrollment | implemented; real Node JVM and Android Keystore coverage |
| Native direct-text chat list, composer, search and message view | implemented; actual Android launcher bidirectional direct-text gate passed at 230ca41; exact release-candidate gate remains required |
| Existing Loom Direct v1 encryption | independent Java/Dart fixtures; real Node 0.10.18 and 0.10.19 tested |
| Durable encrypted local outbox/inbox, peer pins, replay checks, receipts | implemented; device regression gate required |
| MLS groups, multi-node federation, DTN, attachments, calls | not in this first direct-text candidate |
| Desktop | future after Android interoperability |

Do not treat a green build or a protocol fixture as a published, complete production messenger. The first signed prerelease is gated by actual Android onboarding and encrypted bidirectional message acceptance against a disposable original Node, both pinned-server JVM integration runs, native unit tests/lint/build and dedicated certificate signing. The existing Flutter client remains supported.

## Build and verification

See [build](BUILD.md), [real-node integration](docs/REAL-NODE-INTEGRATION.md), [alpha release CI](docs/alpha-release-ci.md), [security](SECURITY.md) and [engineering progress](PROGRESS.md).

- The actual Android application is in `loom-android/app`.
- `loom-android/node-identity` and `node-transport`: verified node discovery and bounded HTTPS transport.
- `loom-android/device-auth`: identity/recovery, device proofs and bundles, verified Loom Direct v1 crypto.
- `TMessagesProj*` and `TMessagesProj_Modules`: preserved upstream source reference for selective UI reuse, not built into the independent Loom APK.

## License

The upstream source is from [Telegram Android](https://github.com/TelegramMessenger/Telegram-Android); GPL v2 or later notices and the repository license remain in place. Loom protocol code is implemented independently. See [UPSTREAM.md](UPSTREAM.md).
