# Security Summary

**Reviewed Files**: Android Private Vault cryptography core (`rust/vault_crypto/*`, `NativeVaultCore.kt`, `RustVaultCrypto.kt`, `VaultModule.kt`), key management (`VaultKeyCore.kt`, `VaultKeyHeader.kt`, `VaultKeyManagerImpl.kt`, `Pbkdf2Sha256.kt`, `KeyWrap.kt`, `RecoveryCode.kt`), file encryption and TDLib upload routing (`VaultFileServiceImpl.kt`, `TelegramRepository.kt`, `VaultTempFilesImpl.kt`, `SecureTempDir.kt`), vault index persistence (`VaultStoreImpl.kt`), remote lock and authentication (`RemoteLockProtocol.kt`, `AuthService.kt`, `KeyVault.kt`, `SqlCipherSupport.kt`), Android manifest/UI security (`AndroidManifest.xml`, `SettingsActivity.kt`, `file_provider_paths.xml`, `proguard-rules.pro`, `app/build.gradle`), and CI/preflight automation (`build-rust.sh`, `build-apk.yml`, `security-preflight.py`).

**Issues Resolved**: 11 security and architecture gaps remediated across native Rust cryptography isolation, Private Vault TDLib document routing, memory zeroization, full-file authentication, rollback-protected index recovery, unlock throttling, and screen-capture protection.

### Issues Resolved

| Area | Issue | Fix Applied |
| :--- | :--- | :--- |
| Cryptographic Isolation & Third-Party SDKs | Vault encryption previously relied on Google Tink and Kotlin/JVM crypto classes, leaving sensitive key copies in garbage-collected JVM memory. | Removed `tink-android` and all Kotlin crypto primitives; moved all AEAD, streaming encryption, key derivation, CSPRNG, HMAC, and padding into pure Rust (`rust/vault_crypto` -> `libvault_crypto.so`) with `#![forbid(unsafe_code)]`, `zeroize`, LTO, symbol stripping, and `panic = "abort"`. |
| Passphrase Key Derivation | New vaults relied solely on PBKDF2-HMAC-SHA256 instead of a memory-hard KDF. | Added native Rust Argon2id v1.3 (`m_cost >= 65536` [64 MiB], `t_cost >= 3`, `p_cost >= 4`, >= 16-byte `OsRng` salt) as Vault header v2 while preserving v1 PBKDF2-HMAC-SHA256 compatibility inside Rust. |
| Vault Upload Routing | Encrypted files need strict separation from Telegram's media compression pipeline (`sendPhoto`). | Staged Rust-encrypted files exclusively to `cacheDir/vault_out/<uuid>.enc` using 64 KiB buffered `EncryptorBE32<XChaCha20Poly1305>` streams and enforced `TdApi.InputMessageDocument` (`disableContentTypeDetection = true`, `thumbnail = null`), keeping `InputMessagePhoto` strictly for unencrypted standard uploads. |
| Partial Plaintext Exposure | Streaming decryption previously yielded early chunks before verifying trailing authentication tags and padding. | Updated `VaultFileServiceImpl.openDecrypted` and Rust `decrypt_file` to authenticate every chunk tag and trailing zero-padding byte into `cacheDir/vault_temp/` before exposing plaintext, securely wiping partial files on any failure. |
| Secret Handling Across FFI | Secret strings and unzeroed arrays can linger on the JVM heap. | Passed all passphrases, recovery codes, keys, and remote-lock pairing secrets across JNI strictly as `ByteArray` buffers wiped via `.fill(0)` in `finally` blocks, and wrapped all Rust secret buffers in `Zeroizing` / `ZeroizeOnDrop`. |
| Vault Index Recovery & Anti-Rollback | A missing or corrupted local `entries.bin` blocked recovery snapshot import, category ordinals were fragile across enum changes, and the rollback counter file was unauthenticated. | Enabled verified recovery snapshot import when local `entries.bin` is missing or damaged while still enforcing the anti-rollback floor; switched serialization to v2 category names; authenticated the per-store rollback counter anchor under `VaultKey`. |
| Concurrent Unlock Throttle & Clock Skew | Parallel unlock calls could race past the failed-attempt counter, and wall-clock jumps could bypass lockouts. | Serialized passphrase, passphrase-change, and recovery-restore attempts with `attemptMutex` and enforced monotonic same-boot `elapsedRealtime` backoff persistence. |
| Temp File Exposure & Secure Wipe | Decrypted temp files needed strict private cache scoping and native overwrite before unlink. | Confined decrypted files to `cacheDir/vault_temp/`, scoped `FileProvider` strictly to `shared_inbox/` and `vault_temp/`, and routed file deletion through symlink-safe Rust `secure_wipe_file` (64 KiB zero-overwrite + `sync_all` + truncate + unlink). |
| Screen Capture Protection | `SettingsActivity` lacked window screenshot blocking despite holding API credential inputs and security toggles. | Applied `WindowManager.LayoutParams.FLAG_SECURE` to `SettingsActivity` alongside `LoginActivity`, `ReleaseHubActivity`, and all Private Vault screens. |
| Stream Zero-Read Spin & Padding Overhead | Malformed streams returning `0` bytes could loop indefinitely, and very large files (> 256 MiB) needed bounded padding overhead. | Added a consecutive zero-read guard (`MAX_CONSECUTIVE_ZERO_READS = 16`) across streaming loops and added Padmé proportional padding above 256 MiB inside Rust. |
| Auth Credential Normalization & Keystore Key Size | Whitespace around `apiHash` was trimmed when sent to TDLib but not when saved locally; remote-lock Keystore key generation omitted explicit 256-bit sizing. | Normalized `trimmedHash` before persisting credentials in `AuthService` and explicitly enforced `.setKeySize(256)` on Android Keystore AES-GCM key generation. |

### Safeguards Verified

| Protection | Verified Implementation |
| :--- | :--- |
| Android-Exclusive Architecture | Web prototype files removed; repository contains exclusively the Kotlin Android app and Rust `vault_crypto` native crate. |
| 4-ABI Alignment with TDLib | `scripts/build-rust.sh` and `.github/workflows/build-apk.yml` cross-compile `libvault_crypto.so` for `arm64-v8a`, `armeabi-v7a`, `x86_64`, and `x86` into `app/src/main/jniLibs/<abi>/`. |
| Off-Main-Thread FFI Execution | All Rust FFI operations (`encryptFile`, `decryptFile`, `deriveKeyArgon2id`, `secureWipe`, `encryptStream`) run on `Dispatchers.IO`. |
| Hardware Keystore & Encrypted Databases | TDLib (`databaseEncryptionKey`) and SQLCipher Room keys are generated via Rust `OsRng`, wrapped with Android Keystore (`AES/GCM/NoPadding`), and stored in `noBackupFilesDir`. |
| Auto-Backup & D2D Exclusion | `android:allowBackup="false"`, `data_extraction_rules.xml`, and `backup_rules.xml` exclude all databases, SharedPreferences, and TDLib directories from cloud backup and device transfer. |
| Panic-Safe JNI & R8 Protection | Every JNI function wraps execution in `catch_unwind` with `panic = "abort"` in release builds; `proguard-rules.pro` preserves `NativeVaultCore`, `VaultTamperException`, and `VaultLockedException`. |
| Automated Preflight & CI Gate | `scripts/security-preflight.py` validates 25 release security checks automatically before Gradle test, lint, and APK assembly. |

## PoC Verification

### 1. Vault Encrypted Image Upload Routing (`InputMessageDocument` vs. `InputMessagePhoto`)
- **Scenario**: Adding a JPEG/PNG image to the Private Vault.
- **Verification**:
  1. `VaultFileServiceImpl.protect` stages the source file into private app cache and invokes `RustVaultCrypto.encryptFile` on `Dispatchers.IO`, producing `context.cacheDir/vault_out/<uuid>.enc` (`VXE1` header + 64 KiB `EncryptorBE32<XChaCha20Poly1305>` chunks + Padmé zero padding).
  2. `TelegramRepository.uploadVaultCiphertext` validates the randomized `.enc` filename against `VAULT_REMOTE_NAME_REGEX` and constructs `TdApi.InputMessageDocument` with `disableContentTypeDetection = true` and `thumbnail = null` (never `InputMessagePhoto`), keeping the original filename and MIME type solely in the encrypted local Vault store.
  3. `finally` securely wipes both the staging copy and `<uuid>.enc` via Rust `nativeSecureWipeFile`.

### 2. Full-File Authentication Before Plaintext Exposure
- **Scenario**: A single byte is flipped in the final ciphertext chunk of a multi-chunk Vault file stored on Telegram.
- **Verification**:
  1. `file_crypto::decrypt_file` in `rust/vault_crypto/src/file_crypto.rs` (unit test `streaming_file_encrypt_decrypt_and_wipe_roundtrip`) decrypts chunks in 64 KiB steps and authenticates the final Poly1305 tag plus trailing zero-padding bytes before returning.
  2. Upon detecting the modified byte, Rust invokes `secure_wipe_file(output_path)` and returns `VaultError::Tamper`, mapped across JNI to `VaultTamperException` so zero unverified plaintext remains on disk or reaches viewers.

### 3. Argon2id Minimum Parameter Enforcement & Key Zeroization
- **Scenario**: Attempting to downgrade Argon2id memory cost below 64 MiB or salt below 16 bytes, or inspecting Kotlin passphrase handling.
- **Verification**:
  1. `kdf::argon2id_derive` (`argon2id_enforces_minimum_parameters_and_is_deterministic`) rejects `m_cost < 65536`, `t_cost < 3`, `p_cost < 4`, and `salt.len() < 16` with `VaultError::InvalidArgument`.
  2. `VaultKeyHeader.decode` enforces the same minimums on v2 headers and binds all Argon2id parameters into the AEAD associated data (`aadPassphraseArgon2id`), causing tampered headers to fail tag authentication.
  3. `VaultKeyCore` passes passphrases strictly as `ByteArray` on `Dispatchers.IO` and wipes `passphraseBytes`, `vaultKeyBytes`, `passphraseWrapKey`, and `recoveryWrapKey` inside `finally`.

### 4. Corrupted Local Store Recovery & Tampered Rollback Counter Protection
- **Scenario**: Local `entries.bin` is corrupted or its `.counter` anchor is tampered with before importing a sealed backup snapshot.
- **Verification**:
  1. `VaultStoreImplTest` verifies that `importSealedSnapshot` recovers cleanly when local `entries.bin` is corrupted while still rejecting any snapshot whose monotonic version is below the authenticated counter floor.
  2. Modifying the sealed `.counter` file triggers `VaultTamperException` on load instead of silently resetting the rollback counter to `0`.

### 5. Static Preflight & 1-to-1 JNI Symbol Consistency
- **Scenario**: Automated static verification of all 24 JNI symbols across Kotlin and Rust plus 25 preflight security rules.
- **Verification**:
  1. `python3 TelegramStorageApp/scripts/security-preflight.py` verifies all 25 security controls with 0 release blockers.
  2. Cross-language JNI verification confirms an exact 1-to-1 match between every `@JvmStatic external fun native...` in `NativeVaultCore.kt` and every `#[no_mangle] pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_native...` export in `rust/vault_crypto/src/jni_bridge.rs`.
