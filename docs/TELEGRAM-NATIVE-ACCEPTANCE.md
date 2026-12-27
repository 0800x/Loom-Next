# Genuine Telegram Android port acceptance

This gate intentionally **does not accept** the earlier independent Android UI in
`loom-android/app`. The app under test must be built from the existing upstream
Telegram module and its original app entrypoint, with a Loom transport only.

Preview identity:
- Build: `./gradlew -PloomNative=true :TMessagesProj_AppStandalone:assembleAfatDebug :TMessagesProj_AppStandalone:assembleAfatDebugAndroidTest`
- Package: `io.loom.next.telegrampreview` (distinct from the old rejected preview)
- Version name: `0.0.1-alpha-telegram-preview`
- Launcher: `org.telegram.ui.LaunchActivity`
- Application: `org.telegram.messenger.LoomApplicationLoader`

The new workflow `.github/workflows/loom-next-telegram-native.yml` is an
independent gate, job `telegram-native`. It must be successful for the actual
commit before any native preview is treated as verified. Gate results from the
old standalone Android app are not evidence of this genuine port.

1. Inspect the built APK's decoded manifest and every DEX class definition.
   Require the real Launcher, DialogsActivity, ChatActivity, RecyclerListView,
   DialogCell and ChatMessageCell. Require no unexpected exported components,
   explicit backup/cleartext disabled, no Firebase initialization component
   or Google project credential resources, and no known Telegram credentials
   from the exact upstream baseline in any APK payload. Require only INTERNET
   and ACCESS_NETWORK_STATE, with a package-local AndroidX receiver permission
   permitted only if declared signature-protected.
2. Install the exact built app and instrumentation APK on a disposable rooted
   API 35 x86_64 emulator. Insert and verify IPv4+IPv6 OUTPUT firewall guards:
   the installed application's exact UID may contact only IPv4 loopback TCP
   port 17483. All guest non-loopback egress is blocked globally (including
   resolver/system service network traffic), while counting application-owned
   IP packet attempts. The original pinned Node is exposed via `adb reverse`
   and disposable TLS, not any production endpoint.
3. Clear app data and cold-start by the actual component name; verify resumed
   LaunchActivity, process alive and zero Node/off-node app-UID packets for the
   20-second observation. No automatic network selection or Telegram requests
   before user onboarding.
4. Clear app data and run exactly one actual instrumentation method:
   `org.telegram.ui.LoomTelegramEndToEndTest#genuineTelegramLauncherAndBidirectionalDirectText`.
   It must verify the instantiated genuine LaunchActivity, actual displayed
   DialogsActivity and ChatActivity fragments/views, zero/empty original
   Telegram credential configuration (including APP_ID, APP_HASH and known
   Google/Huawei defaults), real two-account encrypted direct text roundtrip via
   the pinned Node, retained identity/device and chat through activity restart.
   Do not mock the server, transport or screens. The test must send status markers
   after its assertions using the AndroidJUnit instrumentation:
   ```java
   Bundle markers = new Bundle();
   markers.putString("LoomGateLaunchActivity", "pass");
   markers.putString("LoomGateDialogsActivity", "pass");
   markers.putString("LoomGateChatActivity", "pass");
   markers.putString("LoomGateNoTelegramCredentials", "pass");
   markers.putString("LoomGateEncryptedRoundtrip", "pass");
   markers.putString("LoomGateRestart", "pass");
   InstrumentationRegistry.getInstrumentation().sendStatus(0, markers);
   ```
   Missing/skipped test or any missing marker is failure. App-UID IPv4/IPv6
   denied counters must still be zero, and allowed Node TCP packets nonzero.
5. The preview APK is downloadable from Actions only if all gate steps pass.
   A stable version needs a separate exact-SHA and signing/release gate for this
   actual variant; do not reuse the obsolete standalone release workflow.

Node source: exact original release 0.10.18
(`0800x/Loom@0cc390fb33183b5c303e112efc2277dc07cd3a54`).
No production writes. This is separate from the prior Java protocol matrix.

## Limits
APK class-presence checks alone cannot prove real screen use; explicit
instrumentation is mandatory. UID firewall counters detect attempted app-owned
IP egress during the observed scenario and block guest external IP egress;
they are not a formal proof about every lifecycle path, future behavior, or
DNS attempts through Android system-resolver IPC. The test is not a full
security audit, group/media/call/federation acceptance, or a full Flutter
legacy-client runtime interoperability test. The egress guard is CI-only and
must not weaken production TLS verification. The local synthetic fixture tests
verify the gate's fail-closed checks, not Android APK/emulator behavior.
