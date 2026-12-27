# Own public profile (display-name-only parity seam)

Proposed isolated overlay on Loom Next `acc881624ac97aded905d7d5579e8bb959307cc0` (unchanged ChatApi base blob `9e54b6e7d5bb4be4024e9b2671eefc92f88f8a54`; integrated RealNodeIntegrationTest base blob `acf1e5c05b14cfad6b4baa5e93d426f030522879`). Not yet a genuine Telegram UI feature or a release.

## Original protocol evidence

Both original Node pins (0.10.18 `0cc390fb33183b5c303e112efc2277dc07cd3a54`, 0.10.19 `f8e6fe326bc33d8ec6da04e8b7a6225cd6849825`) have the same routes:

- `services/loom_server/src/bootstrap/server.ts:316–323`: authenticated requests match bearer session, account/device rate limits and signed device request proof; `686–694` GET/PUT `/api/v1/profile`, no-store response. GET reads by authenticated account ID; PUT validation before update, max 512 KiB body.
- `services/loom_server/src/storage/sqlite_store.ts:75–89` and `postgres_store.ts:39–57`: response `{address,displayName,avatar:{png:null|base64,color:0..5},revision:null|UUID}`. PUT takes complete displayName plus avatar and writes a new UUID revision transactionally. **Neither server supports conditional PUT/If-Match or compare-and-swap.**
- `services/loom_server/src/profile/profile.ts:8–78` validates canonical bounded PNG, allowed chunks, CRC, dimensions 1–256, noninterlaced 8-bit format, bounded zlib scanlines, filter 0–4; allows null PNG and color 0–5, displayName ≤80 UTF-16 code units.
- `services/loom_server/src/bootstrap/server.ts:709–717` and `federation/routing_store.ts:120–138`: own exact-address resolution contains identity material, home node and published device bundles.

## Production integration seam

```java
try (AccountEnrollment.DeviceContext context = enrollment.openDeviceContext();
     ProfileApi api = new ProfileApi(node, pin, context.session,
         context.identityPublicKey, context.local, context.signingSeed)) {
    ProfileApi.Snapshot snapshot = api.read();
    // Hold snapshot on the enrollment-scoped controller, not the View.
    // Present only address, displayName, avatarColor/hasAvatar and read-only identity.
    ProfileApi.Snapshot updated = api.updateDisplayName(expectedSnapshot, newName);
}
```

ProfileApi uses the existing ChatApi signed HTTPS transport with explicit pinned node, exact origin, verified challenge, no redirects and bearer/device proof. It binds the session account/address/device/identity and locally verified device fingerprint, resolves the exact own identity and active device, and rejects another device's snapshot. Avatar JSON is validated and preserved byte-for-byte, never replaced with null or default color unintentionally. Snapshot's raw PNG and binding are private; no arbitrary image upload or image rendering is exposed. Device signing seed remains only in closeable API/DeviceContext. The exact profile and peer-resolution responses permit a bounded 1 MiB to accommodate the original 450,000-character base64 PNG and signed device bundles.

The name update validates a fresh server snapshot against the visible edit's revision, name and avatar. A stale snapshot raises `ProfileApi.StaleProfileException` before any PUT; reload and ask the user to reapply their intended edit. A malformed response/transport failure after PUT raises `ProfileApi.UncertainUpdateException`; refresh current state before retrying instead of blindly resending. Returned update must preserve exact avatar, requested normalized name and new non-null revision. The original Node does **not** implement CAS; concurrent-device edit between the fresh comparison and PUT can still be last-writer-wins and cannot honestly be claimed prevented. Future server protocol support is required for race-free concurrent edits. The app should serialize local worker operations and discard late results from an old enrollment generation; disable editing during save, do not auto-retry mutation, and preserve draft text on conflict/uncertain result.

Display names are bounded, disallow controls/bidi override and malformed surrogate pairs, retain Persian ZWNJ and normal Unicode emoji. Existing invalid/noncanonical or unsupported avatar/profile fails closed rather than replacing it. This slice is public profile metadata, not E2EE private profile content, and does not implement contacts enumeration, avatar picking/upload, account deletion, username change, bio, phone number, or cross-home federation.

## Verification

- Exact base ChatApi Git blob matched the GitHub connector read at acc881624.
- ECJ 17 compiled the changed production classes and tests against the previous real shared Node classes.
- Four ProfileApiValidationTest methods passed: Persian/Unicode normalization and rejection, null/all 6 avatar colors and canonical PNG, invalid schema, invalid encoding/oversize/header/chunk/CRC/truncation/scanline rejection.
- Exact unchanged original Nodes 0.10.18 and 0.10.19 run locally under the existing disposable SQLite/TLS integration harness. Both JUnit RealNodeIntegrationTest runs passed, including original signed enrollment/refresh, two-party encrypted messages, actual file upload/download/receipt and revoke. New actual profile tests verify default/null-avatar read, cross-account snapshot and wrong signer/device rejection, Persian rename visible to peer, idempotent no-change, stale revision refusal, and preserving an existing 256×256 incompressible PNG above the old 256 KiB response bound exactly across rename; untouched Bob profile remains unchanged. Test-only signed raw request seeds existing avatar, intentionally not exposed as UI feature.
- No production endpoint, original Node modification, real user account writes, remote commits, actual Android profile UI/instrumentation, Android device test or release claim.
