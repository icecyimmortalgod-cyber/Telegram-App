# Telegram Personal Cloud Storage — Android Architecture (Kotlin UI + Rust Crypto Core)

This repository is exclusively an **Android** application built with **Kotlin** (UI, lifecycle, Room + SQLCipher, WorkManager, TDLib client) and a native **Rust** cryptography engine (`TelegramStorageApp/rust/vault_crypto` → `libvault_crypto.so`).

## Architectural Boundaries

1. **Kotlin UI & Android Platform Layer (`TelegramStorageApp/app/`)**
   - Zero cryptographic primitives in Kotlin/Java and zero third-party crypto SDKs (Google Tink removed).
   - Every sensitive password, recovery code, key, and pairing secret crosses JNI strictly as a `ByteArray` and is immediately wiped (`fill(0)`) inside a `finally` block.
   - All native FFI calls (`encryptFile`, `decryptFile`, `deriveKeyArgon2id`, `secureWipe`) execute on `Dispatchers.IO`.
   - `WindowManager.LayoutParams.FLAG_SECURE` is enforced on `LoginActivity`, `SettingsActivity`, `ReleaseHubActivity`, and all Private Vault activities.

2. **Rust Cryptography Core (`TelegramStorageApp/rust/vault_crypto/`)**
   - No `unsafe` blocks (`#[forbid(unsafe_code)]` on every module except the JNI export bridge), `zeroize` (`Zeroize` / `ZeroizeOnDrop` / `Zeroizing`), panic-safe JNI (`catch_unwind` + `panic = "abort"`), LTO, and symbol stripping in release builds.
   - **Key Derivation**: `argon2` (Argon2id v1.3, minimum `m_cost = 65536` [64 MiB], `t_cost = 3`, `p_cost = 4`, >= 16-byte `OsRng` salt) for new Vaults, plus PBKDF2-HMAC-SHA256 for v1 Vault headers.
   - **Streaming File Encryption**: `chacha20poly1305` (`XChaCha20Poly1305`) via `aead::stream::EncryptorBE32` / `DecryptorBE32` over 64 KiB buffered `std::fs::File` chunks (`VXE1` format) with Padmé size-bucket padding, plus wire-compatible `AES256_GCM_HKDF_1MB` decryption.
   - **Secure Wipe**: Symlink-safe zero-overwrite + `sync_all()` + unlink (`secure_wipe_file`).
   - Cross-compiled via `cargo-ndk` for all 4 TDLib ABIs (`arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`) into `app/src/main/jniLibs/<abi>/libvault_crypto.so`.

3. **TDLib Upload Routing & Storage Isolation**
   - **Private Vault uploads**: Encrypted in Rust to `context.cacheDir/vault_out/<uuid>.enc` and sent **exclusively** through `TdApi.InputMessageDocument` (`disableContentTypeDetection = true`, `thumbnail = null`) — never `InputMessagePhoto`. Original filenames, MIME types, and thumbnails stay strictly inside the encrypted local Vault store / SQLCipher Room database.
   - **Standard (unencrypted) uploads**: May use `TdApi.InputMessagePhoto` / `InputMessageVideo` when media preview inside Telegram is enabled.
   - **Decrypted previews**: Authenticated completely into `context.cacheDir/vault_temp/`, served only via scoped `FileProvider` with `FLAG_GRANT_READ_URI_PERMISSION`, and securely wiped by Rust in `onStop()` / close.
   - **TDLib & Room encryption**: Random 32-byte keys generated in Rust `OsRng`, wrapped in Android Keystore (`AES/GCM/NoPadding`), stored inside `noBackupFilesDir` / excluded from Android Auto Backup and D2D transfer.

## Building & Verifying

```bash
# 1. Test Rust cryptography core & KAT vectors
cd TelegramStorageApp/rust/vault_crypto
cargo test --no-default-features
cargo build --release

# 2. Cross-compile libvault_crypto.so for arm64-v8a, armeabi-v7a, x86_64, x86
cd ../..
bash scripts/build-rust.sh

# 3. Run security preflight, JVM unit tests, lint, and APK assembly
python3 scripts/security-preflight.py
./gradlew testDebugUnitTest lintDebug assembleDebug
```