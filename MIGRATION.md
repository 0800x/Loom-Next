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
