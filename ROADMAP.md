# Roadmap

1. Preserve original Telegram pin and original Loom source. Historical isolated Preview proved Loom Direct-v1 backend, but the owner rejected the app architecture; do not distribute it again.
2. Extract tested backend/custody/recovery into session-core (done); support explicit later recovery backup, never defer encrypted identity custody or server approval.
3. Build the actual upstream `TMessagesProj_AppStandalone` Loom variant with guarded ApplicationLoader/LaunchActivity, real ActionBarLayout, no original Telegram credentials, push or MTProto. Verify manifest and actual startup, then compile/test the existing DialogsActivity and ChatActivity direct text path. **Current gate; no APK delivery before pass.**
4. Verify genuine Android launcher/UI, direct encrypted bidirectional messages, actual restart and local recovery against pinned original Node; fix actual upstream runtime dependencies rather than inserting the rejected independent chat view.
5. Expand original Telegram UI/underlying Loom protocol parity: search/contact/profile/settings, secure content/replies/reactions, encrypted media/attachments, then MLS/OpenMLS group membership/state, calls, secure federation and DTN. Audit each real source seam and test using real Node; no Telegram network fallback or fake capability.
6. Build official actual-app release variant with dedicated stable protected signing environment and exact gate. No public tag while missing signing credentials/protection. Desktop only after Android parity.
