# Vault Release 2 integration report

## Integrated

- Tracks A–G are merged into the Step 0 Android project.
- Hilt now binds the production `VaultKeyManagerImpl`, `TinkVaultCrypto`, `VaultStoreImpl`, `VaultTempFilesImpl`, `VaultFileServiceImpl`, and `VaultPanicImpl`. The production fake implementations were removed; their test doubles now live under `src/test`.
- `VaultFileServiceImpl` streams source bytes through Tink streaming AEAD into an encrypted cache file, uploads only the random 24-character filename and ciphertext through the app's existing Telegram category channels, and records the wrapped per-file key and remote message reference in the encrypted local store.
- Opening a file downloads ciphertext, unwraps its per-file key, and returns a decrypting stream. The ciphertext staging file is deleted when the stream closes. The viewer reads images to completion and uses `VaultTempFiles` for PDF/video previews.
- `UploadActivity` now has a Protect in Vault switch. Protected uploads go through setup/unlock and the Vault file service; ordinary uploads retain the existing queue path.
- The existing main-screen settings button now offers Vault and Settings. The browser includes the soft panic button and strict-default shake trigger; the existing Quick Settings tile is bound to the real panic service.
- `VaultAutoLock` remains initialized by the application. A startup entry point starts the temp-file lock watcher so previous-run plaintext temp files are wiped on process start and temp files are wiped when the vault locks.

## Security and product notes

- Telegram receives ciphertext with a random name; the human-readable filename and file metadata remain in the encrypted local Vault index. Vault ciphertext is placed in the app's existing per-category Telegram channels, not a separate Vault-only channel.
- The upload-screen switch preserves the source file (`hideOriginal = false`). The existing move helper supports removal after upload when requested; content providers may refuse deletion, so removal is best-effort.
- The browser does not generate thumbnails yet; entries display category, name, size and date.
- Panic controls use soft panic by default. Hard panic and new-phone recovery remain outside Release 2.
- Track B's requested `enableBiometric()` contract extension was not applied because `VaultContracts.kt` is frozen and the Release 2 flow does not require re-enabling biometrics after panic. The request remains documented in `docs/vault/REQUESTS.md`.
- Track D's one-time recovery code is not persisted across activity/process recreation. If setup is interrupted before the user confirms saving the code, the app needs an explicit restart/recovery policy before release.

## Verification status

- XML parsing succeeded for all 113 XML resources/layouts.
- Production source under the Vault package contains no fake Vault bindings; fake implementations are test-only.
- Kotlin syntax diagnostics did not report parser errors in the changed integration files, but this is not a compilation result.
- `./gradlew testDebugUnitTest --offline` could not start: the Gradle 8.9 wrapper distribution is not cached and the environment could not resolve `services.gradle.org` (`UnknownHostException`). No Android SDK/device build was available, so JVM tests, Android compilation, `assembleRelease`, R8, and device behavior remain unverified.

## Required release checks

1. Run `./gradlew testDebugUnitTest` and fix all compile/test failures.
2. Run `./gradlew assembleRelease` to verify Tink/R8 packaging.
3. On API 23–28 and API 30+, test setup, passphrase unlock, strong-biometric unlock, biometric enrollment invalidation, soft panic, and panic tile behavior.
4. Test a real Telegram protect/download/open/delete round trip for each file category, including a tampered/truncated remote ciphertext file.
5. Verify that the Telegram document filename is the generated random name and that no real filename or plaintext appears in the sent message/caption.
6. Test picker return, background timeout, process restart temp-file cleanup, and recovery-code interruption behavior on a device.
