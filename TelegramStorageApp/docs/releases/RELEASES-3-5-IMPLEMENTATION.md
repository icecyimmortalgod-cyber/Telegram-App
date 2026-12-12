# Combined Release 3–5 implementation report

This delivery builds on Release 1 (redesign, calendar, search, details, upload queue) and the Release 2 Vault integration already present in the supplied project.

## Release 3 — Vault hardening

### Implemented
- Persistent passphrase/recovery-attempt counter and exponential delay: 1, 2, 4, 8, 16, 32 and then 60 minutes maximum. The last 100 attempt timestamps are retained; no passphrase is stored.
- Best-effort Telegram Saved Messages alert containing only the attempt number and timestamp.
- Remote lock pairing using a random 256-bit secret. The secret is encrypted with an Android Keystore AES-GCM key on each paired phone. Lock commands are HMAC-SHA256 signed, time-bounded to pairing time/future clock skew, and replay-checked. A valid command locks the Vault and wipes decrypted temporary files.
- Offline new-phone/hard-panic recovery bundle: wrapped Vault-key header plus the already-encrypted Vault index. Restore requires the recovery code and an existing or newly chosen passphrase, rebuilds the phone-bound Keystore secret, restores the index, and can re-enable strong biometrics.
- Device-risk checks for common root indicators, enabled accessibility services, and active secondary displays/casting.
- Health check now reports Vault state, entry count, strong-biometric availability, device-risk warnings, and performs a small crypto seal/open self-test while unlocked.
- Existing Tink streaming AEAD remains responsible for detecting altered, truncated, wrong-key and swapped Vault ciphertext.

### Limitations
- Remote lock is received while this app process is running and TDLib is connected. Android process termination or force-stop can delay receipt until the app runs again; this is not a push-guaranteed always-on remote lock.
- Pairing is a manually transferred code, not a QR flow. All devices must use the same code. Rotating it requires pairing each device again.
- Guest mode hides the Vault shortcut and locks the Vault; it is not a separate Android guest account or a full restricted session.
- Risk scanning is best-effort and cannot prove that a device is malware-free. No location or camera collection is implemented.

## Release 4 — Reliability

### Implemented
- Thirty-day recycle bin. Moving a normal library file to the bin hides its Room row but retains the Telegram message. Refresh re-hides trashed messages after channel sync so they do not reappear in the active list. Restore re-inserts the row; permanent deletion removes the Telegram message. Expired items are purged after Telegram confirms deletion.
- Weekly maintenance worker rechecks up to 20 stale hash-bearing files per run on unmetered Wi-Fi while charging, and processes expired recycle-bin items.
- Verified marker appears after Telegram confirms an upload. Later integrity checks compare downloaded bytes with the stored SHA-256 hash. Recompressed image uploads are excluded from byte-for-byte rechecks.
- Restore drill authenticates and re-imports the sealed local Vault index while unlocked.
- Offline recovery export saves the wrapped key header and sealed Vault index as one file.
- Local streaming split/reassembly helper for large files (default part size 1,900 MiB).
- Smart upload charging-only rule is added alongside the existing Wi-Fi-only rule. WorkManager waits for charging; an upload is aborted/queued for retry if charging stops mid-send.

### Limitations
- The offline recovery export is a key/index recovery bundle, not a standalone archive of every encrypted file. The actual encrypted file payloads remain in Telegram and need an internet connection to restore/open.
- The large-file split/reassembly utility is present and tested as a local file utility, but multipart upload/download manifests are not yet connected to the Telegram library. The app's existing Telegram per-file limit still applies to normal uploads.
- Restore drill checks the local sealed index, not a complete disaster-recovery download of every remote file.
- Weekly maintenance samples up to 20 eligible files per run; it does not synchronously re-download the entire library.

## Release 5 — Daily features

### Implemented / reused
- Existing on-device filename search, calendar, category browsing, file details and built-in photo/video/PDF viewing are retained.
- Favorites, tags and named albums are stored as local metadata and can be edited from the Release tools screen.
- Duplicate review checks up to 10 same-name/same-size candidates (each at most 50 MiB), downloads them and compares SHA-256 bytes before showing confirmed groups. Extra copies can be moved to the recycle bin.
- Free-space action clears the TDLib preview cache; the existing dusty-file review remains available from Home.

### Limitations
- Duplicate scan is intentionally bounded to avoid large surprise downloads; it can miss duplicates with different names or files larger than 50 MiB.
- Favorites, tags and album names are local to this app installation; they are not synced to another phone.
- Free-space cleanup clears preview cache only; it does not delete user-saved Downloads or Telegram originals.

## Entry point and version
- Main screen settings menu now includes **Release tools**. Guest mode hides the Vault shortcut.
- GitHub Actions release gate now runs JVM unit tests, Android lint, debug APK build, and minified release APK build on Android SDK 35.
- App version is advanced to `versionCode 5`, `versionName 1.4.0` for the combined release bundle.

## Verification
- XML parsing passed for all 113 XML files.
- `RecoveryBundleCodec.kt` and `FileChunker.kt` compiled with the standalone Kotlin compiler and their round-trip/split-reassembly checks passed. The Vault key-core recovery flow was compiled with in-memory platform stubs and exercised for new-phone and hard-panic recovery. New Android/JVM unit tests were added but the Gradle test task could not run.
- Full Android compilation, unit-test suite, release/R8 packaging and device tests are **not verified**. `./gradlew testDebugUnitTest --offline` could not start because Gradle 8.9 is not cached and this environment cannot resolve `services.gradle.org` (`UnknownHostException`).
- Before release, run `./gradlew testDebugUnitTest`, `./gradlew assembleRelease`, and test remote lock across two real devices, recovery on a clean second phone, a hard-panic restore, recycle-bin restore/purge, charging interruption, and large-file split/reassembly.
