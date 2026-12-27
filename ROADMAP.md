# Roadmap
1. Pin upstream (done), audit and compile untouched baseline (attempt blocked locally), add CI and isolated native node probe.
2. Verify signed discovery and identity/pinning; own-device key storage and request-signature fixtures.
3. Implement auth/device linking, secure session vault, device proof and key bundles.
4. Implement direct-v1 sealed boxes and signatures, sync/store/reconnect/read receipts; two clients against isolated Loom server. No usable messaging release until gate passes.
5. Adapt Telegram native UI modules without Telegram initialization. Benchmark on physical low/mid/high tier devices.
6. MLS, media, groups/calls, federation/DTN and desktop only after underlying interoperability.
