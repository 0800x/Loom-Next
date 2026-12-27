# Testing
Baseline compile is not verified: local Gradle download network failure. CI should test native bootstrap independently, validate lint and build outputs/checksums, and separately compile untouched upstream against pinned SDK/NDK/submodules. Never publish baseline APK. Protocol gate: signed discovery (tampered/wrong authority/key), canonical proof known-answer fixtures, token expiry/replay, secure key lifecycle, encrypted send/receive in both directions with Flutter, offline recovery, read markers, no plaintext/Telegram connections. Measure profile builds on real phones under seeded data, p95 frame time and jank; no claimed benchmark before actual test.

Discovery fixture generated independently with Python cryptography Ed25519 and public RFC8032 seed #1; expected key, node ID/signature fixed in JUnit. Tests cover tampering, authority, node ID and pin change. Pending CI; phone verification not performed.

Device proof fixture independently generated SHA-256 body and credential digests in Python; tests assert exact newline bytes and reject injection. No real signing/authentication attempted.
