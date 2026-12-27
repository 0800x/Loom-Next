# Loom Next

<img src="assets/brand/loom-next-readme-512.png" width="120" alt="Loom Next original logo">

Native Android client under development for the independent [Loom network](https://github.com/0800x/Loom). This repository preserves the Telegram Android source history as a foundation for selective UI reuse; it is **not** a Telegram network client or a functioning Loom messenger yet.

## Status
| Feature | State |
|---|---|
| Upstream source baseline | pinned; compilation blocked locally at Gradle download |
| Native node setup | isolated HTTPS metadata and signed node discovery/pinning; CI verified, diagnostic only |
| Identity, device linking, direct encrypted messaging | not implemented |
| MLS groups, federation, DTN, calls | not implemented |
| Desktop | future after Android interoperability |

See [architecture](ARCHITECTURE.md), [roadmap](ROADMAP.md), [build](BUILD.md), [security](SECURITY.md), [testing](TESTING.md) and [progress](PROGRESS.md). The independent `loom-android` app is a metadata-check harness only, without Telegram runtime or authentication. No installable messaging release until the interoperability gate passes. Existing Flutter Loom remains supported.

## License
The upstream source is derived from [Telegram Android](https://github.com/TelegramMessenger/Telegram-Android); its GPL v2 license and notices remain in place. Loom protocol behavior is implemented independently, not by copying incompatible GPLv3-only code. See [UPSTREAM.md](UPSTREAM.md).

## Source layout
- `loom-android/app`: native Android entry point, node-setup UI, localization and visual assets; currently an experimental metadata probe, not a messenger.
- `loom-android/node-identity`: verifies Loom federation discovery signatures and node ID, with independent known-answer fixtures. No account keys.
- `loom-android/node-transport`: independent Java library for HTTPS node requests and transport tests. No Android or Telegram dependencies.
- `TMessagesProj*`, `TMessagesProj_Modules`: preserved upstream reference for staged reuse. See [migration map](MIGRATION.md).

Node verification uses first-use explicit fingerprint comparison, then rejects changed saved node IDs. This is a public identity pin, not TLS certificate pinning or proof of account authentication.

`loom-android/device-auth`: account identity derivation and signed device-request proof headers with known-answer tests; not an account session or credential storage.

The first real native release target is **0.0.1-alpha**. It must connect safely to existing Loom nodes, exchange encrypted messages with the existing Loom client and use the Telegram-derived native visual architecture. The metadata probe remains internal and is not that release.
