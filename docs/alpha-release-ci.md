# Loom Native 0.0.1-alpha release procedure

The workflow **Loom Next signed alpha release** runs only on the explicit `v0.0.1-alpha` tag. Do not tag an incomplete diagnostic probe. Merely merging this workflow does not create, build, publish or modify a production Node.

## Candidate preconditions

1. Candidate must be on the existing develop lineage; no force-push or branch replacement.
2. Set Android versionName to `0.0.1-alpha`, versionCode to at least 3, use clean release package ID `io.loom.next` (distinct from internal diagnostic `io.loom.next.bootstrap` and original Loom `app.loom.messenger`); preserve data/key policies for this release identity.
3. Confirm native controller actually supports onboarding, actual authenticated account/device enrollment, real conversation and encrypted direct text send/receive, and real persistent restart, not mock-returned data. Confirm required emulator test `io.loom.next.session.LoomMessengerEndToEndTest.nativeOnboardingAndBidirectionalDirectText` exists and passes. Do not rename or waive the gate in lieu of implementing the test.
4. Existing workflows must remain active on tag pushes: development checks, the genuine Node 0.10.18/0.10.19 pinned-version matrix and Android API 35 emulator. The tag release verifies all three companion runs match the exact tag and SHA. It inspects specific job steps and actual non-skipped JUnit XML from current-attempt artifacts, including both Node matrix runs, two Android Keystore methods, and the real Android native end-to-end method. The signed release build additionally runs release-unit tests, release lint, and assembleRelease; the uploaded debug preview artifacts are **never** released.

## Required protected signing environment

Use a dedicated long-lived Android app signing key, never the default debug key. If a valid dedicated release key already exists, preserve it, and do not generate or distribute secrets casually. Keep a secure offline backup. Create the repository-specific GitHub Environment `loom-next-release-signing` under Settings > Environments; configure the following as **environment secrets and variable**, not tracked files, repository-wide build credentials, or original Loom credentials. Configure deployment/tag protection restricting official signing to release tags (initially `v0.0.1-alpha`); use required reviewers according to the owner's release policy. The connector does not create/configure protections or register the private secrets. Merely referencing an environment in workflow source is not proof it is protected.

| Type | Name | Value |
|---|---|---|
| Secret | LOOM_ANDROID_KEYSTORE_B64 | Base64 of the existing private release keystore (no newline) |
| Secret | LOOM_ANDROID_KEYSTORE_PASSWORD | Keystore password |
| Secret | LOOM_ANDROID_KEY_ALIAS | Release key alias |
| Secret | LOOM_ANDROID_KEY_PASSWORD | Key password |
| Variable | LOOM_ANDROID_CERT_SHA256 | Independently verified SHA-256 of the release certificate, 64 hex digits, optional colons |

The secret values are not in this repository. The dedicated `sign` job alone uses this environment and has no checkout. The `Loom Next signing readiness` no-checkout probe uses the same environment but receives only Boolean presence indicators; it cannot read/expose credential values. A tag-only protected environment may block the develop probe. Do not remove tag protection merely to obtain a green badge: use a narrowly reviewed trusted-develop readiness allowance if permitted, or verify exact secret/variable names in environment settings without reading values. A prior repository-level probe is not evidence that environment-specific settings are configured. Obtain the actual public certificate digest locally with `keytool -list -v -keystore /private/path/loom-release.jks -alias YOUR_ALIAS`; do not share passwords or private key in chat, logs, repo, or build artifacts. Missing or mismatched values fail signing. The signing job receives only the unsigned APK and evidence; it does not check out repository code, does not invoke Gradle with access to passwords, and removes temporary keystore and aligned APK on exit.

## Release creation

After all development gates and E2E are verified, commit version metadata and the release CI overlay. The repository owner/release lead explicitly creates and pushes the exact tag on that approved candidate commit:

```bash
git tag -a v0.0.1-alpha <approved-sha> -m 'Loom Native 0.0.1-alpha'
git push origin refs/tags/v0.0.1-alpha
```

This does not deploy to or mutate the production Loom node. CI gates on *tag-triggered* runs of the exact source SHA. A tag pushed too soon will block, rather than fall back to a previous successful run. If a failed gate is caused by a code/test change, do not move an already distributed tag; review the cause and use an explicit replacement version/tag policy. A transient CI failure can be re-run **on the same commit** after correction of external setup. Latest attempts must pass and provide evidence.

Only after gate, actual unsigned release build, SHA verification, alignment, secure signing and expected certificate verification will the workflow create a GitHub **draft prerelease** with:
- Loom-0.0.1-alpha.apk
- SHA256SUMS, APK-SIGNATURE.txt, APK-METADATA.txt
- RELEASE-GATES.json, COMMIT.txt
- explicit unsupported features and verification limitations in release notes

No publication is automatic; owner must review and publish the draft. The official package uses its own ID and stable dedicated certificate. The earlier probe and current preview use distinct packages, so do not silently uninstall or erase any device data. Signed APK is not a guarantee of zero bugs, universal hardware support or independent security audit.

## Validation performed for this overlay

- GitHub live connector confirmed current development gate names and successful job names at 0d84e887, both Node revisions and the API 35 custody step/artifact name; they are used literally.
- Local YAML parsed successfully and every shell script passed bash -n.
- Four mocked fail-closed Python tests passed: reject wrong tag/SHA, missing/skipped test, failed or incomplete workflow, and custody-only Android test evidence.
- This overlay does **not** create/tag/sign/upload any release on its own and has not run on GitHub Actions. CI is intentionally blocked until the integrated device test and actual signing configuration are available.

Internal debug APKs use distinct `io.loom.next.preview` / `0.0.1-alpha-preview` identity and Loom Preview label. The official unsigned `io.loom.next` release variant is also compiled/linted/tested on normal development CI, but only the exact-tag dedicated signing workflow may publish an official APK. A debug preview is not an update to or from the official package.
