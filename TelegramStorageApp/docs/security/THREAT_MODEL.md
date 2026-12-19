# Private Vault — Threat Model & Hardening Checklist

This document states clearly what the Android **Private Vault** (`TelegramStorageApp`) protects against, what it does **not** protect against, and how each security control is implemented.

## Scope

- **In scope (end-to-end encrypted):** Files added to **Private Vault** (`VaultFileServiceImpl`, `TinkVaultCrypto`, `VaultKeyCore`, `VaultStoreImpl`).
- **Out of scope (not E2E encrypted):** Regular category uploads outside the Vault are stored in your private Telegram channels using Telegram's standard transport/cloud storage so Telegram's own apps can preview them.

## What the Private Vault Protects Against

1. **Telegram server inspection or leaked channel contents**
   - Every Vault file is encrypted on-device before upload using **Google Tink** (`AesGcmHkdfStreaming`, AES-256-GCM with 1 MiB segments, HKDF-SHA256, unique random per-file 256-bit key, unique random per-stream salt, Tink segment counter + final-segment authentication, and entry-bound AAD).
   - No real filename, MIME type, thumbnail, or category is uploaded: Vault payloads use plain random `.dat` names with no caption (older uploads: `<uuid>.enc` with a `#tgs-vault` caption, removed automatically), `thumbnail = null`, `disableContentTypeDetection = true`, coarse authenticated size-bucket padding (`VaultPadding`, 64 KiB–4 MiB buckets), and a **single dedicated private Vault channel** (`TG Storage - Data`, empty description; older installs are renamed from `TG Storage - Vault`).
2. **Tampering, truncation, chunk reordering, or file swapping**
   - Tink `AesGcmHkdfStreaming` authenticates each segment's index and final-segment flag; `UnpaddingInputStream` drains and verifies all trailing zero padding bytes through Tink's final tag; `VaultStoreImpl` seals the index with AES-256-GCM and a monotonic counter to reject index rollback.
3. **Casual physical access, screenshots, recents previews, and cloud backups**
   - All Vault screens set `FLAG_SECURE` and `android:excludeFromRecents="true"`.
   - Vault auto-locks immediately on **screen-off** (`ACTION_SCREEN_OFF`), on app switch/idle timeout, or via Panic mode / signed remote-lock commands.
   - Passphrase fields set `IME_FLAG_NO_PERSONALIZED_LEARNING`, disable autofill and view state saving, and block copy/cut/paste menus.
   - `android:allowBackup="false"`, `dataExtractionRules`, `fullBackupContent`, and `noBackupFilesDir` exclude Vault keys, index, and databases from Android cloud backups.
4. **Offline brute force of a stolen phone**
   - Passphrase unlocking uses 600,000-iteration PBKDF2-HMAC-SHA256 bound to a non-exportable Android Keystore HMAC key (preferring **StrongBox** hardware security module on Android 9+ with automatic TEE fallback), plus monotonic exponential backoff and Saved Messages failed-attempt alerts.
   - Sensitive Vault actions (offline `.vrb` export, Telegram encrypted index backup, and passphrase rotation) require re-entering the passphrase even when unlocked by biometrics.
5. **Device loss, factory reset, biometric reset, or app reinstall**
   - A 160-bit recovery code + encrypted recovery bundle (`.vrb` offline export **or** encrypted backup stored in the dedicated private Telegram Vault channel) restores the master key and encrypted file index without exposing plaintext to Telegram.
   - Passphrase rotation (`Change Vault passphrase`) re-wraps the master key under a fresh salt without re-encrypting stored files.
6. **Local disk / preview leakage**
   - Vault image previews decrypt straight into memory and zero their byte buffers when done.
   - Vault PDF first-page previews decrypt into an anonymous in-memory descriptor (`Os.memfd_create`) on Android 11+ with zero disk writes (and immediately erase temp files right after rendering on Android 10 and earlier).
   - Vault logs and crash paths exclude filenames, keys, passphrases, and session tokens (checked by `scripts/security-preflight.py`).

## What the Private Vault Does NOT Protect Against (Honest Limits)

1. **A rooted phone, active malware, or compromised keyboard/OS**
   - `DeviceRiskScanner` displays a non-blocking warning in `VaultBrowserActivity` and `ReleaseHubActivity` when root indicators, unexpected `FLAG_DEBUGGABLE`, active accessibility services, or casting displays are detected, and StrongBox prevents extracting hardware-backed keys while locked. However, once you unlock the Vault on a compromised device, malware with root or screen/memory privileges can read decrypted data in memory or capture keystrokes.
2. **Forensic recovery of original files on flash storage**
   - Enabling original-file removal after importing into the Vault performs a best-effort `ContentResolver.delete`. On flash storage (wear leveling, media caches, cloud photo sync), deleted originals may remain recoverable outside the app's control.
3. **Guaranteed zeroing in JVM memory**
   - Key material and passphrases are kept in `ByteArray`/`CharArray` and overwritten with zeros promptly to **minimize exposure in memory**, but because the JVM garbage collector can relocate or copy heap objects before zeroing, memory wiping is best-effort rather than an absolute guarantee.
4. **Large video previews & Telegram per-file size limits**
   - Vault video playback still streams through an app-private temp file wiped on lock/stop/destroy (to avoid out-of-memory crashes on large videos).
   - A streaming `FileChunker` split/reassembly helper exists and is unit-tested, but is **not yet wired** to Telegram multipart upload/download manifests; single Vault files still respect Telegram's 2 GB (or 4 GB Premium) per-file limit.
5. **Telegram account takeover, rate limits, or account suspension**
   - Using Telegram for bulk storage can trigger flood waits or account restrictions, and anyone who compromises your Telegram account can **delete** your encrypted files even though they cannot read them.
   - **Recommended operational practice:** Use a dedicated Telegram account for Vault storage, enable Telegram's **Two-Step Verification** (cloud password), and maintain an independent offline backup (plus your recovery code stored separately) for irreplaceable data.
6. **Tampered/repackaged APK distribution without a backend**
   - `DeviceRiskScanner` checks unexpected `FLAG_DEBUGGABLE` and displays the installed APK signing certificate SHA-256 fingerprint for manual verification. Full **Play Integrity API** attestation requires a backend server to verify signed verdicts and is not included in this standalone client.
7. **Coercion or weak passphrases**
   - Security depends on choosing a strong passphrase (ideally 5+ random words) and storing the recovery code securely offline.

## Verification & Independent Review

- **Automated static gate:** `python3 TelegramStorageApp/scripts/security-preflight.py`
- **JVM crypto, padding, and fuzz tests:** Run `./gradlew :app:testDebugUnitTest` (includes `TinkVaultCryptoTest`, `VaultPaddingTest`, `VaultCryptoFuzzTest`, `VaultKeyCoreTest`, `VaultStoreImplTest`, `RecoveryBundleCodecTest`, `FileChunkerTest`).
- **Supply chain:** Dependabot and GitHub dependency-review workflows track dependency updates; keep dependencies minimal, protect the release signing keystore outside the repo, and verify real-device upgrades and an independent cryptographic review before relying on the Vault for high-stakes secrets.

## Intruder photos (opt-in)

- Off by default; turned on from the unlocked Vault, which asks for the camera permission at that moment.
- After a wrong Vault passphrase (not biometrics), at most one front-camera picture every 5 seconds is taken while the unlock screen is visible. Android shows its camera indicator.
- Pictures are encrypted (AES-256-GCM, Android Keystore key that never leaves the phone), stored in app-private storage, never sent to Telegram, and only the newest 10 are kept.
- Viewing needs the Vault unlocked. Clearing app data deletes them. A thief who wipes the app also wipes the pictures; this feature records, it does not protect.

## Safe share (temporary copies)

- "Share safely" hands another app a temporary copy, never the original or a permanent link. The copy lives in the app's private cache and is served through a one-off FileProvider link.
- It stops working at the chosen time (10 minutes, 1 hour or 24 hours) or when you press "Stop sharing": the link permission is revoked and the copy is deleted. A background job and an app-start check delete expired copies; at most 20 shares are kept.
- Location and camera details are removed from JPEG photos before sharing (other formats are shared as they are).
- Limit: no server is involved, so once the receiving app has opened the file it may keep its own copy. Stopping cannot take that back.
- Vault files cannot be shared this way (they would have to be decrypted first).

## Private channel (videos with no in-app record)

Files marked Private (upload-screen switch, or videos chosen from a private folder) go to their own Telegram channel ("TG Storage - Sync", archived) and are never recorded in the app's file list. The app keeps only a hash ledger (`private_sent_ledger`: SHA-256 of uri, size and modified time, plus the send time) so the same file is not sent twice. There is no Private screen; the files are viewed in the Telegram app.

**Protects against:** someone browsing the app (Home, Recent, search, calendar, stats, widgets, trash) finding private files; names or previews of private items in the upload sheet and notifications (generic text "File"); a private-folder video reaching a normal channel.

**Does not protect against:**
- Anyone who is signed in to the Telegram account can open the channel. It is **not encrypted** (unlike the Vault). Use a separate storage account with Two-Step Verification, a Telegram passcode, and review active sessions.
- Loss of the channel loses the files: the app cannot list, find, restore or delete them.
- After a reinstall the ledger is gone, so the same videos may be sent again (a channel with the same title is reused if the account is an admin there).
- Originals stay in the phone's Gallery unless "remove from phone after upload" is ticked on the upload screen (Android 11+, media-store files only). Even then, deleted originals can remain recoverable on flash storage, and the app asks for a system confirmation first. The URIs waiting for that confirmation are in app-private preferences (`remove_after_upload`).
- **Move to Private** (file screen): a file the app lists is downloaded, sent to the Private channel, then deleted from its normal channel and the list (no trash). A copy may remain in TDLib's preview cache until "Clear preview cache". Its original name is kept on the Private copy so it can be found in Telegram.
- **Frame scan:** the on-device scorer (not chosen yet) can only route a video to Private or leave it waiting. It never routes to a normal channel.
- While a private upload is queued, its URI is in `pending_uploads` (encrypted database, removed when the upload finishes). Videos waiting for a choice from a private folder are listed by URI in app-private preferences (`private_review`) until resolved.

**Rules for new code:** log nothing about private files; never add a `FileCategory` for them; never insert a `telegram_files` row for them.

## Offline Vault copies (`.vd` files)

"Save offline" (long-press a Vault file) writes a `.vd` file to a place the user picks; "Bring back" reads one and uploads it to the Vault channel of the Telegram account signed in at that moment. A `.vd` holds the same encrypted blob that is in Telegram plus the entry's details (name, type, size, wrapped file key) sealed under the Vault key. Its file name is random. Nothing in it is readable without the passphrase and recovery code.

**Purpose:** the Vault survives a banned, lost or deleted Telegram account. Restore the keys (passphrase + recovery code + the offline recovery bundle), unlock, then Bring back each `.vd`.

**Does not protect against:**
- Losing the recovery code or passphrase: the `.vd` is then unreadable for good.
- A `.vd` is only as safe as the place it is kept. It is encrypted, but anyone holding it can try to guess the passphrase offline, so use a long passphrase.
- Bring back checks the file's structure and that it opens with this Vault's key, but not every encrypted chunk; a damaged copy is only caught when the file is opened in the viewer.
