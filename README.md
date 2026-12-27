# Loom Next

<img src="assets/brand/loom-next-readme-512.png" width="120" alt="Loom Next original logo">

Genuine Telegram Android upstream-derived client for the independent [Loom network](https://github.com/0800x/Loom). The earlier isolated Native Preview was rejected as the wrong architectural direction and is historical only. The active target is the **actual** `TMessagesProj_AppStandalone` application, using original upstream `LaunchActivity`, `ActionBarLayout`, `DialogsActivity`, `ChatActivity`, `DialogCell`, `ChatMessageCell` and `ChatActivityEnterView`, with explicit Loom backend/presentation injection instead of Telegram accounts and MTProto.

## Current integration

- Tested Loom identity, recovery, signed device transport, encrypted local store and direct-text coordinator live in reusable `loom-android/session-core`, `node-transport`, `node-identity`, and `device-auth`.
- Actual upstream app variant: `./gradlew -PloomNative=true :TMessagesProj_AppStandalone:assembleAfatDebug`. The original Telegram baseline remains pinned and builds without the property. The genuine Loom variant requires Android 7.0/API 24 or newer because a retained upstream Android AAR requires API 24; no SDK override is used. The internal acceptance build targets 64-bit ARM and x86_64, and the distributable preview is ARM64-v8a only (no 32-bit support). An internal x86_64-only genuine smoke gate accelerates runtime iteration and never distributes an APK; successful smoke is followed by a full two-ABI APK and full real emulator acceptance. Only then derive the ARM64-specific APK with identical retained payload bytes, equal debug signing certificate, APK alignment, package and ABI checks. ARM64 hardware runtime is not separately tested. The original upstream build retains its complete ABI set.
- Loom-specific startup strips Telegram components/credentials and hard-denies Telegram account/MTProto initialization. Deferred recovery backup keeps identity encrypted and can be reopened later.
- Actual upstream dialogs/chat direct-text paths are being integrated and **must pass** the dedicated genuine Telegram launcher, structure, isolated real Node and emulator gate. No new APK is distributed until that gate passes.
- Full Telegram UI/backend feature parity (groups/MLS, attachments, calls, DTN/federation, notifications, settings) is not yet complete; no fake controls or fallback to Telegram.

See [architecture](ARCHITECTURE.md), [roadmap](ROADMAP.md), [actual Telegram acceptance](docs/TELEGRAM-NATIVE-ACCEPTANCE.md), [security](SECURITY.md), [engineering progress](PROGRESS.md). The old standalone signed-release trigger is explicitly disabled; official `0.0.1-alpha` must be built from the genuine application and use a dedicated protected signing environment, not the rejected preview.

## License

Upstream [Telegram Android](https://github.com/TelegramMessenger/Telegram-Android) source and GPL notices are preserved. Loom protocol code is implemented independently. Original Loom server/source and Telegram baseline history are unchanged.
