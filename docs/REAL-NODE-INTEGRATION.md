# Real Loom Node integration gate

This check runs the actual original Loom Node application (not a mock or copied server implementation) in a separate checkout with its locked npm dependencies. Exact revisions:

| Node version | Original source revision |
|---|---|
| 0.10.18 | `0cc390fb33183b5c303e112efc2277dc07cd3a54` (`v0.7.2-beta.1` release) |
| 0.10.19 | `f8e6fe326bc33d8ec6da04e8b7a6225cd6849825` |

Both use the real Easy-mode SQLite database and filesystem attachment store, with open registration, federation/calls/LAN discovery disabled, a fresh ephemeral identity and data directory. The only reachable interfaces are bound to loopback. A disposable HTTPS proxy presents a generated IP-SAN certificate; only the JUnit process adds trust for this certificate. No production transport security rules are bypassed. The test refuses any URL other than the fixed loopback endpoint.

CI runs the independent matrix in `.github/workflows/loom-next-real-node.yml`. To reproduce locally from a Loom-Next checkout with Java 17, Android SDK 36, Node >=22.16, OpenSSL and keytool:

```bash
git clone --branch v0.7.2-beta.1 https://github.com/0800x/Loom.git /tmp/loom-upstream-0.10.18
git -C /tmp/loom-upstream-0.10.18 checkout --detach 0cc390fb33183b5c303e112efc2277dc07cd3a54
npm ci --prefix /tmp/loom-upstream-0.10.18/services/loom_server
bash scripts/with-staging-node.sh /tmp/loom-upstream-0.10.18 ./gradlew -p loom-android :app:testDebugUnitTest --tests io.loom.next.session.RealNodeIntegrationTest --no-daemon --rerun-tasks
```

The test exercises actual Loom Next `NodeTransport`, `DiscoveryVerifier`, `AccountApi`, `AccountIdentity`, `DeviceBundle`, `DeviceProofSigner`, `VerifiedDevice`, `DirectMessageCodec` and production `ChatApi`: signed discovery; Alice/Bob account registration; public device enrollment; repeat publication of the identical bundle with a signed request; refresh; lookup of authenticated public device bundles; signed encrypted Persian/emoji text; duplicate client message ID idempotence; sender's exact ciphertext delivered to separate recipient conversation; decrypt with local agreement key; recipient delivery and read receipts, durable encrypted outbox snapshot/restore, rejection of a wrong agreement key, and explicit signed device revocation with a changed active device snapshot. Message, conversation, resolve, sync, receipt and revoke requests all go through actual production ChatApi. Android chat screen/lifecycle must still be separately exercised.

This is a JVM integration check, not an Android instrumentation/emulator check, cross-Node federation, production PostgreSQL/S3, push notification, or Flutter runtime interoperability test. It does not claim release readiness for capabilities beyond these direct-message operations. A separate device/emulator acceptance test and legacy-client real interop still matter.

The current ChatApi intentionally supports same-node direct text only. It refuses cross-node addresses and non-direct/unsupported message types; controller enforces explicit identity pins, persistent authenticated-message replay dedupe, and checks active recipient snapshot before retrying immutable ciphertext. The signed revoke operation wipes only its in-memory API signing-seed copy after server confirmation; controller handles durable session custody.
