# Android project preflight fixes

## Changes made

1. Added `.github/workflows/android-release-gate.yml` at the Android project root. On pushes to `main`/`master`, pull requests, and manual dispatch it sets up JDK 17 and Android SDK 35, then runs:
   - `./gradlew testDebugUnitTest`
   - `./gradlew lintDebug`
   - `./gradlew assembleDebug`
   - `./gradlew assembleRelease` (minified R8 build)
   It uploads debug and release APKs as workflow artifacts when the gate succeeds.
2. Added an R8 keep rule for `ReleaseMaintenanceWorker`, which WorkManager instantiates by class name.
3. Made the remote-lock command codec use `java.util.Base64` rather than Android's Base64 API so its cryptographic command protocol can be exercised in local JVM tests. Android Keystore persistence still uses Android Base64.
4. Added `RemoteLockProtocolTest` coverage for valid signatures, a mismatched pairing code, stale/future timestamps, and command tampering.

## Checks run in this environment

- Parsed all 113 Android XML files: **pass**.
- Checked app components declared in `AndroidManifest.xml` against source files: **pass**.
- Kotlin/JVM smoke test for `FileChunker` split/reassembly: **pass**.
- Kotlin/JVM smoke test for `RecoveryBundleCodec` round-trip: **pass**.
- Kotlin/JVM smoke test for remote-lock signature and timestamp validation: **pass**.

## Checks not run

The full Android build cannot be run in this environment. `./gradlew --version` attempts to download Gradle 8.9 and fails with `java.net.UnknownHostException: services.gradle.org`. No Android SDK (`android.jar`) is installed here either. Therefore the following remain unverified until the workflow runs on GitHub or the project is built on a machine with Android Studio:

- Kotlin/Java Android compilation and generated ViewBinding/Hilt/KSP code
- `testDebugUnitTest` (including the newly added remote-lock tests)
- Android lint
- Debug APK packaging
- Minified R8 release APK packaging
- Instrumented Room migration and physical-device tests

## Product limitations that are not compile errors

The previous Releases 3–5 report still applies. In particular, Telegram multipart upload/download is not connected to `FileChunker`; offline recovery does not include all encrypted file payloads; remote lock is process/connection dependent; pairing has no QR flow; guest mode is not a separate restricted session; duplicate detection is bounded; and favorites/tags/albums do not sync across devices. These are feature-completion items, not things a successful compile can prove.

## GitHub repository root

When uploading, use the `TelegramStorageApp` directory as the repository root. It contains `settings.gradle`, `gradlew`, `app/`, and the `.github/workflows/` folder. If the outer archive folder is pushed as the repository root, GitHub will not discover the nested workflow automatically.
