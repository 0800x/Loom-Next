# Architecture

Original Telegram upstream pin `4a0740dc2a41e53bbb563eee9dafdcf3999bb8d7` is preserved on the immutable upstream baseline. Original Loom reference Node commits 0.10.18 `0cc390fb33183b5c303e112efc2277dc07cd3a54`, 0.10.19 `f8e6fe326bc33d8ec6da04e8b7a6225cd6849825` are read-only.

## Active native application

The active Loom target is the actual upstream `TMessagesProj_AppStandalone` module built with `-PloomNative=true`, depending on the real `TMessagesProj` Android library and its existing resources/native modules. It uses the actual `org.telegram.ui.LaunchActivity` and `ActionBarLayout`, not another independent application. `LoomNativeBridge` has an explicit installed host; no fallback to Telegram. `ApplicationLoader` initializes only Android context/handler in Loom mode; original app initialization, push, proxy, native transport and account controllers are guarded. The Loom manifest strips Telegram and SDK components/permissions, disables backup and cleartext, and exports only the real launcher. Original build mode remains untouched when the property is absent.

Actual `DialogsActivity.forLoom` and `ChatActivity.forLoom` inject opaque Loom conversation/message snapshots into the upstream fragment lifecycle, original RecyclerListView, DialogCell, ChatMessageCell bubble drawing, and ChatActivityEnterView composer/SendButton. Numeric avatar seeds are UI-only and never used as server IDs. Unsupported functionality is not simulated through Telegram RPC.

## Backend

`loom-android/session-core` is the actual shared tested Loom backend extracted from the historical Preview: AccountApi/Enrollment, KeystoreVault, ChatApi, EncryptedChatStore, LoomMessengerCoordinator. It uses `device-auth`, `node-identity`, `node-transport` for Loom Direct v1, verified identities, signed device proof, signed discovery/challenge, dual signed bundles, recovery/deferred backup and exact same-node direct message transport. It exposes real immutable chat/message DTOs, not Telegram objects or mock responses. Content-v1 attachment data/control is safely projected without leaking media keys/capabilities into UI. Actual attachment transfers and MLS remain separate protocol integrations.

The earlier `loom-android/app` Preview is a historical regression adapter only; do not distribute it as the genuine Telegram port. Its unit/device/real-node tests protect the shared backend, but **do not** satisfy the actual Telegram application acceptance gate.

## Release gate

See [docs/TELEGRAM-NATIVE-ACCEPTANCE.md](docs/TELEGRAM-NATIVE-ACCEPTANCE.md). Actual upstream APK structure, launcher cold start with no off-node egress, real Node, actual dialogs/chat fragments, deferred recovery and restart must be verified before an APK is offered. Official signing additionally requires dedicated protected environment and exact release variant evidence. No public tag before that.
