# DTN Android generic custody: isolated engineering gate

Not linked to an APK, UI, account queue, radio, recipient or node/gateway. No delivery claim. Scope is the authenticated device at the pinned node; the future integration must hold the real enrollment mutation barrier's short shared lease during each custody operation and protected transfer, recheck its exact tuple, cancel IO on revocation and release custody before changing credentials. The caller must pass a guard bound to this live lease; a constant true predicate is only appropriate for test fixtures. No cross-account migration or silent reset. Every session owns one thread and both an in-process reservation and an OS file lock; do not share raw link/custody objects with UI.

## Exact source basis

Original pinned Loom Node repositories 0.10.18 `0cc390fb33183b5c303e112efc2277dc07cd3a54` and 0.10.19 `f8e6fe326bc33d8ec6da04e8b7a6225cd6849825`; both have identical `packages/loom_dtn/lib/src` source blobs:

| File | Git blob |
| --- | --- |
| packet_store.dart | 5471ae438abe448e0afe824e35c086b8dc0d53bd |
| replica_intake_store.dart | d29041fec09fce5beac55968e02ea545a8e1c808 |
| router.dart | c4f002a6e393dbd916aa1cca3416b069467bb7c6 |
| sqlite_packet_store.dart | 4defe6315327827b58df46261fcda2b7d100443e |
| transfer_executor.dart | c97407da85519ad4b507e765a2ba044174a1cb62 |
| transfer_store.dart | 7edf9d4ff240b838f527b8d45398867daa470c03 |

Uses the exact committed `DtnWire` and `DtnNearbySession` at Loom-Next `0ffe70e1cf49c1061c1bc0741e1bfb0ab2d5ed92`, not a replacement wire or a simulated handshake. All tests are offline fixtures. Actual end-to-end cryptographic link fixtures use the production signed hello and protected frames. Some additional split/expiry/rejection tests intentionally use a cryptographic peer ACK rather than a second persistent receiving queue; the primary restart/lost-ACK test uses two independent durable custody scopes.

## Semantics and scope

* Local exact immutable source, stable operation/message/packet identity, local hop 0 and copy cap 8, seven-day maximum remaining TTL. Replica hop >= 1, same immutable fingerprint -> first stored replica wins, no duplicate increment; conflicting fingerprint -> no ACK. Received copy budget is capped at eight. No generic route domain is trusted or forwarded.
* `prepareOrResume` only permits the actual authenticated `nearby:<verified device signing fingerprint>` peer advertising store/carry, and never spends the last copy. Forwarded copy count is floor(local copies/2). One exact persisted transfer/frame per source packet; any ambiguous failure retains its reservation, transmission ID, peer and bytes. Never retry by creating a new transfer. `protectPrepared` re-reads the exact durable reservation and records the actual authenticated session it used. `receiveProtectedAck` checks that exact session and exact transmission/packet IDs, then spends via SQLite transaction/CAS; peer's timestamp doesn't decide durable local time. No generic ACK changes recipient delivery; no last-copy recipient/gateway path implemented. `receiveProtectedTransfer` returns a protected ACK only after the actual durable transaction completes. On lost ACK, retry same protected payload with new authenticated session keys and original transmission ID.
* Separate no-backup directory per SHA-256 scoped tuple; AndroidKeyStore AES-256-GCM encrypts original opaque packet bytes, operation/message correlation, exact frame and peer IDs; random wrapped HMAC index key prevents clear lookup identifiers. Authenticated row metadata binds version, state, pending transfer and accepted-peer ledger. Timestamps/copy counts/priority, row count and lengths remain visible as SQLite scheduling metadata. No backup export, no plaintext route or correlation, no key regeneration over existing state. Keystore/database loss refuses to open; don't reset. No guarantee against full filesystem snapshot rollback or deletion by a privileged attacker; this is not hardware monotonic anti-rollback.
* WAL/FULL, explicit transactions, scope lock, strict row bounds. 48 MiB logical encrypted payload, 96 MiB preflight physical budget, 64 MiB capped main SQLite DB, 512 packets and 4096 transfers; WAL/SQLite may transiently require more space for a single transaction. No eviction to satisfy storage. Large valid outer packet may be stored but not forwarded over a link whose protected framing cannot fit. Terminal packet/transfer tombstone retention at least 30 days after terminal event and through TTL; expiry is not a recipient confirmation.
* Conservative deviation: original router supports extra explicitly authorized recipient/gateway handoffs and original executor records terminal failures; this Android scope intentionally implements only generic store/carry and preserves ambiguous prepared sends rather than refunding/replanning them. No end-to-end receipt, account message conversion, direct-node injection, BLE/Wi-Fi/Aware, background service or scheduler in this module.

## Evidence gates

`bash scripts/verify-dtn-custody-host.sh`: six tests, including actual SQLite JDBC transactions + production crypto with explicit test-only desktop Android/JCE shims and separate POSIX process lock contention test. Never included in APK. Actual Android API source compilation is a separate static check, not runtime proof.

`./gradlew -p loom-android/dtn-custody-harness :dtn-custody:connectedDebugAndroidTest`: five on-device instrumentation tests using actual Android SQLite and AndroidKeyStore; `scripts/verify-dtn-custody-device.py` refuses missing/skipped/failing cases. GitHub workflow is isolated from released app and radio; must pass before any app linkage. Actual Android result pending hosted gate; tests not a physical two-phone/radio or original Node delivery gate.
