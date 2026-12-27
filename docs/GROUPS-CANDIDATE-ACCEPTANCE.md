# Optional genuine MLS UI acceptance (not public or default feature activation)
 
Copy new workflow, two verifier scripts, group instrumentation source tree, and merge
the narrow candidate branch of the exact 77fc staging script. No public release,
APK, screenshot or key artifact. Group E2E is separate from unchanged genuine
direct acceptance and uses an independently registered real peer on disposable
Node 0.10.18. Original native Rust/JNI generated x86_64 files must match embedded
APK libraries byte-for-byte, and actual app runtime is confined to exact loopback.
 
Apply these test-only seams to existing latest app build.gradle and direct test:
 
- Conditional instrumentation source dirs: `sourceSets.androidTest.java.setSrcDirs(loomGroupsCandidate ? ['src/loomAndroidTest/java','src/loomGroupsAndroidTest/java'] : ['src/loomAndroidTest/java'])`.
- Conditional `packaging.jniLibs.keepDebugSymbols += ['**/libloom_mls.so','**/libloom_mls_jni.so']` avoids AGP changing either already verified generated ELF.
- Existing `LoomTelegramEndToEndTest.java`: remove only the `private` modifier on static helper methods `waitFor`, `visible`, `dialogPositive`, `fill`, `unique`, `fragment` so isolated candidate test can reuse the actual UI actions in same package. Default direct test remains unchanged otherwise.
- Candidate host must use actual `NewGroup` drawer label and active GroupCreateActivity/GroupCreateFinalActivity/ChatActivity route. If latest host uses different real localized label adjust the exact test selector in candidate class. Actual selector uses exact GroupCreateUserCell address/device fingerprint accessibility, not clicks on fake rows.
- Candidate workflow path-filtered develop push (initial merge will run) or manual dispatch when available, no preview artifacts and no default linkage; requires merged candidate coordinator, UI host group lifecycle and selector/group typed chat. Existing direct workflow must independently pass unchanged before any feature-claim.
 
Test-only second participant enrollment lives in a separate KeystoreVault namespace.
Known remote root and device fingerprints come from its actual locally signed bundle.
Native account root and device fingerprint are independently verified by the test from the actual disposable app's own scoped local enrollment public material; the group test chooses backup Later and reads no recovery words, no actual user credentials, no screenshot. Second peer
uses real own Android Keystore/SQLite, account device pin, encrypted group MLS Welcome
and remote encrypted send; UI selects both displayed native peer device fingerprints
explicitly. Real group persisted through Android activity recreation and actual
upstream DialogCell/ChatActivity navigation. This is Android instrumentation source,
not runtime evidence until hosted emulator passes. 
