# Build
Baseline upstream wrapper Gradle 9.9.2, AGP 9.5.2, Java 17 source/target, Android SDK 36, Build Tools 36.0.0, NDK 27.2.12479018, CMake 3.22.1, 28 gitlinks. `git submodule update --init --recursive --depth=1`; checkout pinned revisions, do not float branches. `./gradlew :TMessagesProj_AppStandalone:assembleAfatDebug --stacktrace --no-daemon` (internal baseline test only; upstream dummy keystore and firebase configuration). Cloud attempt failed downloading Gradle before compilation; Android SDK absent. CI must record actual compile and APK checksums; no baseline APK distribution.

## Independent node probe
`./gradlew -p loom-android :node-transport:test :node-identity:test :device-auth:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` with JDK17 SDK36. No NDK or Telegram submodules needed. Experiment only, default Android debug signature, separate applicationId `io.loom.next.bootstrap`; no messaging release. CI builds only the harness artifact; a separate opt-in baseline job compiles pinned upstream and uploads logs only.

The `node-transport` library can be tested independently with `./gradlew -p loom-android :node-transport:test`. `:app` has no Telegram startup classes or native dependencies. Old harness path is removed on develop.
