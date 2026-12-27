# Authenticated direct reply backend (ac14b56d659a05b47108998e7aee43439d253200)

Patch: loom-reply-backend-ac14b56.patch. Apply only to the baseline or merge
its MessageRow, sendText, receive/queue and render hunks with the concurrent
contacts overlay. No host/upstream Telegram UI changes are included here.

## Integration API

- LoomMessengerCoordinator.sendText(conversationId, plaintext, replyTargetRowId)
  accepts a local opaque row identifier (MessageRow.id); null means normal
  message. The two-argument overload remains intact.
- MessageRow.canReply is true only for verified/pinned same-conversation
  confirmed real messages, with a unique server UUID and preceding order.
  Local pending and attachment draft rows are not selectable.
- MessageRow.reply is a nullable ReplyRow(targetId,sender,preview). targetId is
  the locally known opaque row ID for scroll/reveal; sender is the authenticated
  address and preview is bounded local original content (not a supplied quote).
- Attachment-with-reply from the composer is NOT wired by this patch. UI must
  not silently drop a selected reply target if it is sending a new attachment.
  Existing sent attachments may be quoted safely with sanitized name or caption.

## Exact protocol evidence

Original Loom .18 and .19 SQLite/PostgreSQL createMessage check conversation
membership and idempotent retry, **not reply target membership or existence**.
The source-side row ID is msg_UUID. Same-node direct routing deliberately runs
through the standard signed federation inbound path. In both versions:
services/loom_server/src/federation/service.ts:eventIdForMessage changes
msg_UUID to fevt_UUID; routing_store.ts creates rmsg_UUID on the recipient's
distinct local conversation. The replyToMessageId itself is forwarded unchanged.

Original Flutter messaging_session_controller.sendText constructs
LoomMessageContent v1 reply {clientId,text,sender} inside E2EE; its queue
also supplies the source-side server reply ID to Loom-Direct-v1, which signs
header and includes that ID in authenticated encrypted plaintext. Original
conversation_pane suppresses the header ID only for local pending rows. This
native implementation requires a real confirmed server ID for every reply.

The encrypted store resolves exact msg/rmsg IDs only for outgoing local
selection. Incoming reply resolution can use the deterministic prefix alias
but requires the same UUID, one unambiguous local authenticated row, same
conversation, earlier server order, sender's pinned identity/address and
matching encrypted-content quote metadata if present. No remote fallback quote
text is disclosed. Unsupported/missing/cross-chat targets do not render a quote.

No database version bump, wipe or eager rewrite. Existing verified received
rows missing replyId lazily recover it from their already-authenticated signed
envelope inside the AES-GCM protected store; every new/replayed row persists
the verified value. Queued retries use the stored immutable ciphertext/clientId
and replyId. Conflicting server UUID aliases/receipt IDs fail closed.

## Verification

- Exact original Node .18 /.19 loopback tests via prior scripts/with-staging-node.sh:
  both PASS signed enrollment/profile/text/media plus new reply tests; Bob replies
  to rmsg target, Alice receives unchanged signed header and resolves msg alias,
  Alice replies back, Bob resolves matching counterpart. Immutable retry returns
  same server ID; modified server reply metadata rejected by direct codec.
- 17/17 host session/store tests PASS (ECJ Java17 compile of current production
  session-core + coordinator using explicitly test-only Android shims and JCE
  AES-GCM file vault, not actual AndroidKeyStore).
- Two new Android instrumentation methods in EncryptedChatStoreTest test same/
  cross conversation, forged sender/client/quote text, future/unknown/draft
  target, migration/reopen, immutable queue. Actual AndroidKeyStore runtime
  remains emulator/device CI gate.
- Projection regression ensures file key/capability metadata omitted, Unicode
  excerpts bounded without splitting surrogate, controls do not become quotes.
