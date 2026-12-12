# Architecture Plan — Android Personal Cloud Storage (Kotlin UI + Rust Crypto Core)

## Platform Scope
- **Android-exclusive**: Kotlin for Android UI/platform orchestration + pure Rust (`TelegramStorageApp/rust/vault_crypto` → `libvault_crypto.so`) for all security and cryptography primitives. No web build targets.

## Security & Cryptography Architecture
1. **Zero Crypto in Kotlin / Zero Third-Party Crypto SDKs**:
   - Google Tink removed from Gradle dependencies.
   - `NativeVaultCore` (`libvault_crypto.so`) executes Argon2id (`m_cost >= 65536`, `t_cost >= 3`, `p_cost >= 4`), `XChaCha20Poly1305` `EncryptorBE32`/`DecryptorBE32` 64 KiB file streaming, AES-256-GCM key/blob sealing, wire-compatible `AES256_GCM_HKDF_1MB` decryption, Padmé padding, OS CSPRNG key generation (`rand_core::OsRng`), constant-time remote-lock HMAC verification, and symlink-safe `secure_wipe_file`.
2. **Heap & Keystore Hygiene**:
   - Passphrases, keys, recovery codes, and pairing secrets cross JNI strictly as `ByteArray` buffers wiped in Kotlin `finally` blocks (`fill(0)`) and Rust `Zeroizing` / `ZeroizeOnDrop`.
   - TDLib (`databaseEncryptionKey`) and SQLCipher Room keys are generated in Rust `OsRng` and wrapped in hardware-backed Android Keystore (`AES/GCM/NoPadding`).
   - Android Auto Backup and D2D transfer explicitly exclude all databases, SharedPreferences, and TDLib files (`allowBackup="false"`, `data_extraction_rules.xml`, `backup_rules.xml`, `noBackupFilesDir`).
3. **Private Vault Upload Routing**:
   - Encrypted Vault payloads are staged in `context.cacheDir/vault_out/<uuid>.enc` and transmitted exclusively via `TdApi.InputMessageDocument` (`disableContentTypeDetection = true`, `thumbnail = null`) — never `InputMessagePhoto`.
   - Original filenames, MIME types, and thumbnails are never placed in Telegram captions; they reside exclusively inside encrypted local storage.
   - Standard unencrypted public uploads continue using `InputMessagePhoto` when previewability inside Telegram is requested.
4. **Decrypted File Confinement & Screen Protection**:
   - Full-file authentication completes into `context.cacheDir/vault_temp/` before exposing plaintext, and Rust `secure_wipe_file` overwrites and unlinks temporary files on close, error, or `onStop()`.
   - `FLAG_SECURE` protects `LoginActivity`, `SettingsActivity`, `ReleaseHubActivity`, and all Private Vault screens.
5. **ABI Alignment & CI Verification**:
   - `scripts/build-rust.sh` and `.github/workflows/build-apk.yml` compile `libvault_crypto.so` for all 4 TDLib ABIs (`arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`), execute `cargo test`, run `scripts/security-preflight.py`, and run Gradle unit tests, lint, and APK assembly.
