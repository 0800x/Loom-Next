# Native messenger UI integration

- Target: Loom Next Native, develop baseline 6bc011f8f380fb5d860fa70c6bb0c70f973c7489.
- New component is independently authored for Loom. It delegates layout to existing GPL-2.0-or-later Telegram Android-derived LayoutHelper and loading indicators to existing GPL-2.0-or-later Telegram Android RadialProgressView. Retain the repository LICENSE and their copyright notices. No Telegram runtime/transport/controller or branding.
- Instantiate LoomMessengerView(Context, Delegate) only after authentication has been securely completed. Controller owns session and performs all network/crypto/database operations, posting immutable/copyable snapshots to the main thread.
- showChats(chats,true,null) during refresh, then showChats(actualChats,false,null). Null list retains last snapshot; genuinely empty list renders empty state. Error message may be localized safe user-facing text, never raw credentials or stack trace.
- Delegate.openChat: load selected conversation and call showConversation(id,title,items,loading,error,canSend) on main thread. A response for a conversation other than the visible ID is ignored. Send only when backend crypto/persistence readiness permits. Conversation list should be sorted by controller, and messages oldest to newest.
- Delegate.openSearch(query): perform actual node user lookup, disambiguate if required, never substitute sample contacts; call navigateToConversation(id,title) after selecting a verified result.
- Delegate.sendText(id,text): accepts only real text (no dummy message); invoke sendFinished(id,true,null) only after successful acceptance, then refreshMessages. Status SENT must reflect server acknowledgement; QUEUED/SENDING/FAILED remain explicit. On failure invoke sendFinished(id,false,error) so the draft remains.
- Delegate.signOut: invalidate credentials and clear persistent keys/session according to policy; UI clearSensitiveState removes in-memory conversations and drafts before callback.
- Override Activity.onBackPressed to call handleBack and return when consumed, otherwise use normal Activity behavior.
- English and Persian resources, start/end margins, native RTL and light/dark mode. User-entered content is plain text, not HTML.
- No fake sample chats, delivery receipts or empty successes. No media, calls, reactions or group-specific controls are presented as functional.
- Static resource parity verification passed (24 keys). JVM unit tests supplied but require Gradle/JDK runner. Native UI build/test was not executed in this cloud environment (no Android SDK/JDK); verify on GitHub Actions and real/emulated device before release.
