# Migration
Preserve original source and history. No wholesale package rewrite at baseline. Independent app ID distinct from Flutter and Telegram; never run Telegram initialization/service connections in Loom. Audit each UI module's dependencies on AccountInstance, MessagesController, MessagesStorage, RPC and native JNI before reuse. Build isolated adapters and port selectors/chats incrementally after security contract is implemented. No user data migration or server changes at this stage.

## Staged namespace and directory migration
| Existing source | Proposed Loom-owned destination | Gate |
|---|---|---|
| `loom-next-bootstrap` | `loom-android/app` and `loom-android/node-transport` | Real move; CI rechecks app, transport, lint and resources |
| `TMessagesProj/src/main/java/org/telegram/ui` | `loom-android/ui-components` | Review isolated visual code and dependencies; XML/native screenshots and performance tests |
| `org/telegram/messenger/AccountInstance`, `MessagesController`, `MessagesStorage` | `loom-android/session`, `loom-protocol`, `loom-storage` | Independent Loom device proof, sync, encryption, persistence and compatibility tests before replacing controllers |
| `org/telegram/tgnet` and native MTProto | No Loom production dependency | Verify no Telegram services/credentials or native initialization; keep baseline source for comparison |
| `TMessagesProj_Modules/media`, `webrtc`, `jlatexmath` and native JNI | Selected media components only | License inventory, ABI/API compatibility, build and actual media tests before module/path migration |
| Native MLS and direct crypto | Future Loom-owned `crypto` module or compatible audited shared core | Exact wire fixtures and encrypted bidirectional staging tests |

Do not wholesale rename upstream: Gradle modules, Java/JNI registration symbols, resource IDs, manifest providers, ProGuard/consumer rules, included builds and gitlinks all bind existing names. The pinned upstream branch is immutable; only validated slices move to Loom-owned names. Preserve exact copyright/license notices and confirm compatible grants per file/dependency before reuse. Existing upstream `master` and `upstream` remain unchanged; each new module change is independently revertible.

First selective reuse: `io.loom.next.ui.LayoutHelper` adapts the GPL-v2-or-later Telegram layout helper to a dependency-free native Android subset (original notice retained); the native welcome/node screen actually uses it for the brand, heading, input, and primary action. This is a small verified dependency slice, not a port of chat screens. Next slices must remove AccountInstance / MessagesController / ConnectionsManager dependencies before use.

Second actual Telegram UI slice: GPL-noticed RadialProgressView animation ported without Telegram runtime or global theme, used in native LoomOnboardingView (RTL/English/Persian, dark/light, node entry and explicit account gate). NodeActivity uses that screen; credential gate remains closed because account recovery and secure enrollment are not wired. No fake login, no Telegram service initialization.
