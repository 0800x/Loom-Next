# Loom Next

<img src="assets/brand/loom-next-readme-512.png" width="120" alt="Loom Next original logo">

Native Android client under development for the independent [Loom network](https://github.com/0800x/Loom). This repository preserves the Telegram Android source history as a foundation for selective UI reuse; it is **not** a Telegram network client or a functioning Loom messenger yet.

## Status
| Feature | State |
|---|---|
| Upstream source baseline | pinned; compilation blocked locally at Gradle download |
| Native node setup | isolated read-only HTTPS metadata probe; build unverified |
| Identity, device linking, direct encrypted messaging | not implemented |
| MLS groups, federation, DTN, calls | not implemented |
| Desktop | future after Android interoperability |

See [architecture](ARCHITECTURE.md), [roadmap](ROADMAP.md), [build](BUILD.md), [security](SECURITY.md), [testing](TESTING.md) and [progress](PROGRESS.md). The independent `loom-next-bootstrap` app is a metadata-check harness only, without Telegram runtime or authentication. No installable messaging release until the interoperability gate passes. Existing Flutter Loom remains supported.

## License
The upstream source is derived from [Telegram Android](https://github.com/TelegramMessenger/Telegram-Android); its GPL v2 license and notices remain in place. Loom protocol behavior is implemented independently, not by copying incompatible GPLv3-only code. See [UPSTREAM.md](UPSTREAM.md).
