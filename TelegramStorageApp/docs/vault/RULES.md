# Vault, Release 2: rules for parallel work

Seven tracks (A to G) build the Vault at the same time, each in its own chat. Then one integration
chat merges them. This only works if everyone follows this file. **Read it fully before writing code.**

Package root below: `app/src/main/java/com/example/telegramstorage/`, written as `pkg/`.
Resources: `app/src/main/res/`. The project is **Kotlin + XML layouts + ViewBinding + Hilt**
(no Compose). minSdk 23, Kotlin 2.0, coroutines/Flow.

## 1. The five rules

1. **Edit only the files your track owns** (section 3). Never edit a frozen file (section 4).
2. **Code only against `pkg/vault/VaultContracts.kt`.** Develop and test against the fakes in
   `pkg/vault/fake/`. Do not import another track's classes.
3. **Need a change to a frozen file or contract?** Do not make it. Add an entry to `REQUESTS.md`
   (what, why, the exact proposed text) and work around it with what exists.
4. **Do not bind anything in Hilt.** Give real classes `@Inject constructor(...)` and `@Singleton`.
   The integration step replaces the fakes in `di/VaultModule.kt` with your classes.
5. **Deliver one zip** containing only your files (same folder paths as in the project) plus
   `NOTES.md` (done / not done / anything the integrator must know). No other files.

## 2. Security rules (every track)

- Never log, print, toast or put in an Intent/Bundle/SharedPreferences: passphrases, the recovery
  code, key bytes, plaintext file content or real file names.
- Passphrases are `CharArray`; fill them with zeros as soon as you are done. Same for key byte copies
  from `SecretMaterial.bytes()`.
- Decrypted data lives in memory. The **only** place it may touch disk is `VaultTempFiles`.
- Every vault screen calls `secureVaultWindow()` before `setContentView` (blocks screenshots and
  blanks the recents preview). Screens that show vault content also call
  `finishWhenVaultLeavesUnlocked(keyManager)`. Setup and unlock do not.
- Do not touch `security/AppLock`, `security/LockActivity`, `api/KeyVault`, `api/KeystoreCrypto` or
  `data/AppDatabase`. The vault is separate: it uses STRONG biometrics only (not the phone PIN) and its
  own storage. Do not change the Room schema.
- No analytics, no network calls of your own. Only the integration step talks to Telegram.
- Compile errors only show up at integration (there is no Android SDK in the chats). So: keep logic in
  small pure-Kotlin classes (no `android.*` types) that are unit-tested on the JVM, keep Android glue thin,
  and re-read your code for imports and nullability before delivering.

## 3. Who owns what

| Track | What | Owns (only these) |
|---|---|---|
| **A** | Crypto engine | `pkg/vault/crypto/**`, tests in `src/test/.../vault/crypto/**` |
| **B** | Keys and unlock | `pkg/vault/keys/**` (including `VaultAutoLock.kt`), tests `.../vault/keys/**` |
| **C** | Encrypted file list | `pkg/vault/store/**`, tests `.../vault/store/**` |
| **D** | Setup and unlock screens | `pkg/ui/vault/setup/**`, `pkg/ui/vault/unlock/**`, resources `vault_d_*` |
| **E** | Vault browser and Protect switch | `pkg/ui/vault/browser/**`, resources `vault_e_*` |
| **F** | Secure viewer | `pkg/ui/vault/viewer/**`, resources `vault_f_*` |
| **G** | Panic button and temp files | `pkg/vault/panic/**` (including `VaultPanicTileService.kt`), resources `vault_g_*` |
| **Integration** | Everything else | `pkg/vault/service/**`, `pkg/di/VaultModule.kt`, edits to existing screens, release gate |

**Resource naming.** `strings.xml`, `colors.xml` and the other existing resource files are shared,
so do not edit them. Put your own in new files named for your track and prefix every resource:
- `res/values/vault_d_strings.xml` with names like `vault_d_title`
- layouts `res/layout/vault_d_activity_setup.xml`, drawables `res/drawable/vault_d_bg_card.xml`
- you may **use** existing colors, dimens, styles and drawables (look at `res/values/colors.xml`,
  `themes.xml`, `ui/main/Glass.kt` to match the app's look); you may not change them.

**Stubs.** Step 0 left a placeholder in each owned folder that just calls `finish()`: replace the whole
file, keeping the class name and package (the manifest and `VaultRoutes` point at them):
`VaultSetupActivity`, `VaultUnlockActivity` (D), `VaultBrowserActivity` (E), `VaultViewerActivity` (F),
`VaultPanicTileService` (G), `VaultAutoLock` (B). Activities that use Hilt get `@AndroidEntryPoint`.

## 4. Frozen files (nobody edits these, except Integration where stated)

`pkg/vault/VaultContracts.kt`, `pkg/vault/VaultRoutes.kt`, `pkg/vault/VaultScreenSupport.kt`,
`pkg/vault/fake/**`, `pkg/di/VaultModule.kt` (Integration only), `AndroidManifest.xml`,
`TelegramStorageApplication.kt`, all `build.gradle`/`libs.versions.toml`/`proguard-rules.pro`
(Tink is already added), `res/values/strings.xml` and every other pre-existing file.

## 5. What each track delivers

**A. Crypto** (`VaultCrypto`). Google Tink streaming AEAD, AES-256-GCM in chunks (use
`AesGcmHkdfStreaming`, 1 MB segments). A fresh random key per file; remote names from `SecureRandom`.
`wrapFileKey`/`sealBlob` use the vault key with AES-GCM and bind the given `aad`. Any authentication
failure, truncation or wrong `aad` must raise `VaultTamperException`, never return partial data silently.
Tests: round trip (empty file, 1 byte, exactly one segment, many segments), tamper, truncate, wrong key,
swapped `aad`, names are unique and the right length.

**B. Keys and unlock** (`VaultKeyManager`, `VaultAutoLock`). One random 256-bit vault key. Unlock paths:
(1) passphrase through a slow KDF (Argon2 is not in the dependencies: use PBKDF2-HMAC-SHA256 with a high
iteration count, a random salt, and bind a device secret from the Android Keystore); (2) strong biometric
(`BiometricManager.Authenticators.BIOMETRIC_STRONG` only, a Keystore key that requires user
authentication, invalidated on new enrollment). `setUp` returns the recovery code once and stores only a
form that cannot reveal it. `state` must always be truthful. `lock()` wipes the key and calls `wipe()` on
every `VaultKey` it handed out. `panic` per the contract. `VaultAutoLock` locks after the app has been in
the background for a configurable time (default 60 s). Keep the policy in a pure class with tests, like
`security/LockPolicy`.

**C. File list** (`VaultStore`). Encrypted on the phone, using `VaultCrypto.sealBlob` with the vault key
from `VaultKeyManager`. Your own storage (an encrypted file or your own small database), not
`AppDatabase`. `observeEntries()` emits an empty list while locked. The snapshot carries a monotonically
increasing counter so `importSealedSnapshot` can raise `VaultRollbackException`. Deleting an entry
removes its wrapped key. Tests with the fakes `FakeVaultCrypto`/`FakeVaultKeyManager`.

**D. Setup and unlock screens.** Setup: passphrase + confirm (minimum `VaultPolicy.MIN_PASSPHRASE_LENGTH`),
then the **recovery code shown once**, the user must tick "I saved it" before Continue; no copy to
clipboard, no share. Unlock: the system biometric prompt through `keyManager.unlockWithBiometric(this)`,
and a passphrase field as the alternative; show "panic mode" when state is PANICKED; handle every
`UnlockResult`. Both follow the flow in `VaultRoutes`. Match the app's look (glass cards, sky background).

**E. Vault browser and Protect switch.** The Vault tab: grid/list of `VaultEntry` (name, size, date,
category icon, thumbnail when there is one) from `store.observeEntries()`; tap opens
`VaultRoutes.viewer`; long-press for delete via `fileService.remove`. If not unlocked/set up, start
setup or unlock for a result as described in `VaultRoutes`. Also deliver a reusable
**`VaultProtectSwitch`** custom view (a labeled switch, `isProtectChecked`, a change listener) that the
integrator will place on the upload screen, and a "move existing file into the Vault" entry point
exposed as a function the integrator can call.

**F. Secure viewer.** Opens `VaultRoutes.EXTRA_ENTRY_ID` through `fileService.openDecrypted` and shows
images (decoded from the stream, kept in memory) and PDFs/videos where feasible (video and PDF may need
`VaultTempFiles`; wipe the file when the screen is left). No share/export/open-with. Blurs and locks
(`keyManager.lock()`) when the screen goes to the background. Reuse `ui/viewer/ZoomImageView` by
copying what you need into your own folder, not by editing it.

**G. Panic.** `VaultPanic` and `VaultTempFiles` real classes. Triggers: an in-app panic button as
a small reusable custom view, shake detection (pure-Kotlin detector with tests + a thin sensor wrapper), and the
Quick Settings tile. `trigger` runs `keyManager.panic`, `tempFiles.wipeAll()`, `store.wipeLocal()` and
all listeners, **continuing past any single failure**. `wipeAll` overwrites each file with zeros before
deleting. The real `VaultTempFiles` also wipes any leftover files from a previous run when it is first created.

## 6. Integration checklist (the last chat)

1. Merge the seven zips; read every `NOTES.md` and `REQUESTS.md`.
2. In `di/VaultModule.kt` replace each fake `@Provides` with the real class.
3. Write `pkg/vault/service/` (`VaultFileService`: crypto + store + the existing upload/download code).
4. Put `VaultProtectSwitch` into `UploadActivity`, add the Vault entry to `MainActivity`/Settings.
5. **Release gate:** delete `pkg/vault/fake/` and `VaultFakesTest`; grep that `Fake` appears nowhere under
   `pkg/` outside tests; run `assembleRelease` once to check R8 with Tink.
6. Send the build log of the first build to the integration chat and fix what it reports.

## 7. Definition of done for Release 2

Create the vault, lock and unlock with biometric and passphrase, protect a file from the upload screen,
see it in the Vault tab, open it in the viewer (no screenshot possible), panic locks everything and the
biometric no longer works, and a tampered remote file is refused.
