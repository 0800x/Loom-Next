# Build

JDK 17, Android SDK 36, Build Tools 36.0.0, Gradle wrapper 9.9.2, AGP 9.5.2 are used for the independent Android app. No NDK or Telegram submodules are required to build Loom Next.

```bash
./gradlew -p loom-android :node-transport:test :node-identity:test :device-auth:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

Debug builds are internal Loom Preview candidates (`io.loom.next.preview`, version `0.0.1-alpha-preview`), not signed alpha releases. They have a separate app data namespace and debug certificate; do not use them as a production-only device or expect an in-place update to the official package. Native CI verifies the preview APK signature/metadata and builds/tests/lints the unsigned official release variant without publishing it. The real release application ID is `io.loom.next` (versionCode 3, versionName 0.0.1-alpha); it can coexist with the old diagnostic application `io.loom.next.bootstrap` and original Flutter Loom `app.loom.messenger`.

Real original node integration and Android instrumented gates are described in [docs/REAL-NODE-INTEGRATION.md](docs/REAL-NODE-INTEGRATION.md); the exact-tag signed alpha build and certificate requirements are in [docs/alpha-release-ci.md](docs/alpha-release-ci.md). Never substitute a debug-signed APK for the release or publish before gates pass.

The preserved Telegram Android baseline is separate reference history. Its optional baseline job uses the original pinned Gradle/AGP/NDK/CMake/submodules and does not distribute an APK. Do not mix the Telegram network stack with the independent Loom client.
