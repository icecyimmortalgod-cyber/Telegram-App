# Telegram Personal Cloud Storage (Android)

Turn your **personal Telegram account** into cloud storage (Google Photos / Drive
style). Built in Kotlin with TDLib/MTProto, Room, Hilt, and Material Design.

> This replaces an earlier Flutter attempt (kept on the `archive/flutter-prototype` branch) that used
> `dart:ffi` + `libtdjson.so` and **did not upload photos**. This version uses TDLib's Java binding and
> waits for Telegram's send confirmation before recording a file.

## What it does

- Upload from the in-app picker (several files at once) or from the system **Share** sheet; uploads run in
  the background and survive leaving the app
- Category channels: Images, Videos, PDFs, Documents, Other (each a private Telegram broadcast channel in
  your account)
- Photos and videos are sent as real Telegram photos/videos by default; a Settings switch sends
  everything as untouched original files instead
- Browse by category (grid for photos/videos, list for the rest), search by name, open or download
- Duplicate detection by content: the SHA-256 of each file is stored in its Telegram caption
  (`SHA-256: ...`), so a second phone that syncs the channel also recognises it and skips the upload.
  Files uploaded before this was added have no hash and can still be uploaded twice
- Delete a file from Telegram (file detail screen), storage use per category and a preview-cache cleaner
- Optional Wi-Fi-only uploads and automatic backup of new photos and videos
- Uploads appear in the official Telegram app too (same account)
- Login: phone + SMS code + optional 2FA (not a bot)

## Tech stack

| Layer | Choice |
|-------|--------|
| Language | Kotlin |
| Min SDK | 23 |
| Compile / target SDK | 35 |
| Telegram client | TDLib (MTProto) |
| Local DB | Room |
| DI | Hilt |
| Async | Coroutines + Flow |
| UI | XML + ViewBinding, Material Design |
| Build | Gradle 8.9 wrapper, AGP 8.7, Kotlin 2.0, KSP (versions in `gradle/libs.versions.toml`) |

## Prerequisites

1. **Android Studio** Ladybug (2024.2) or newer with Android SDK 35, and **JDK 17**
   (Android Studio's bundled JDK is fine).
2. **TDLib** — one of:
   - leave it as is: the build pulls the JitPack fork (`com.github.tdlibx:td`), or
   - **vendor the AAR** so builds don't depend on JitPack being up:
     `scripts/vendor-tdlib.sh` downloads it to `app/libs/td.aar` plus a checksum
     (commit both, ideally with Git LFS). `app/build.gradle` uses that file automatically, and
     CI verifies the checksum.
   - (The app uses the Java binding's typed `TdApi` classes, so a bare `libtdjson.so` is not enough on its
     own: the dependency must provide `org.drinkless.tdlib.Client` and `TdApi` plus the native libraries.)
3. **Telegram API credentials** from https://my.telegram.org → API Development
   Tools: `api_id` and `api_hash`.
4. Your phone number (receives the SMS login code).

## Build, test, release

Always use the wrapper (`./gradlew`), never a locally installed Gradle.

```bash
cd TelegramStorageApp
./gradlew testDebugUnitTest        # unit tests (plain JVM, ~seconds)
./gradlew lint                     # Android lint
./gradlew assembleDebug            # debug APK -> app/build/outputs/apk/debug/
```

**CI** (`.github/workflows/ci.yml`) runs wrapper validation, `lint`, `testDebugUnitTest` and
`assembleDebug` on every push to `main` and every pull request, and uploads the reports and the debug APK.

**Releases** (`.github/workflows/release.yml`) build a minified (R8), signed APK + AAB when you push a tag
that matches `versionName` (e.g. `v1.1`), or when you run the workflow by hand. Add these repository
secrets first: `RELEASE_KEYSTORE_BASE64` (`base64 -w0 release.jks`), `RELEASE_STORE_PASSWORD`,
`RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`. The keystore is never stored in the repo. Keep each
release's `mapping.txt` (uploaded as an artifact) to decode crash stack traces.

For a local signed build, put the same four values in `~/.gradle/gradle.properties`
(`RELEASE_STORE_FILE=...`, etc.) and run `./gradlew assembleRelease`. Without them the release
build still works but is unsigned.

Release builds are minified. TDLib's native library looks up the `TdApi` classes and their fields by
name, so `app/proguard-rules.pro` keeps `org.drinkless.**`; if you swap the TDLib binding, check that rule. **Smoke-test every release APK
(login, upload, download)** because R8 problems only show up at runtime.

### Tests

Unit tests live in `app/src/test/` and need no emulator. The risky logic was pulled out of Android
classes so it can be tested directly:

| Logic | Where | Test |
|---|---|---|
| Wait for Telegram's "send succeeded", progress, cancel/Wi-Fi-loss cleanup | `data/SendAndAwaitDelivery.kt` | `SendAndAwaitDeliveryTest` (uses `FakeTdTransport`) |
| Main file / photo sizes of a message | `data/MessageContent.kt` | `MessageContentTest` |
| Search wildcard escaping | `data/SearchQuery.kt` | `SearchQueryTest` |
| Backup failure counting, give-up, flood-wait back-off | `backup/BackupPolicy.kt` | `BackupPolicyTest` |
| Database key + API credential storage, legacy migration | `api/KeyVault.kt`, `api/CredentialVault.kt` | `KeyVaultTest`, `CredentialVaultTest` |
| Category detection, file-name sanitising | `data/TelegramFile.kt`, `data/FileNames.kt` | `FileCategoryTest`, `FileNamesTest` |

`FakeTdTransport` (in `src/test/.../api/`) implements `TdTransport` with the same typed `TdApi` objects
as production: script responses per request class (`respond(TdApi.GetMe::class.java, user)`, `on`, `fail`),
push updates with `emitUpdate(TdApi.UpdateFile()...)`, inspect what was sent with `requestsOfType<TdApi.SendMessage>()`.

## Build options

### Option A: GitHub Actions (no Android Studio needed)

Push this repo to GitHub; the **CI** workflow builds a debug APK on every push. Open the **Actions** tab →
latest run → **Artifacts** → `app-debug-apk`, and install it on your device (enable "Install unknown
apps" for your browser/file manager).

### Option B: Android Studio (local build)

1. Open the `TelegramStorageApp` folder in Android Studio and let Gradle sync.
2. Run → 'app' on a device/emulator (API 23+).

## Push to GitHub

The repository root is the folder that contains `.github/` and `TelegramStorageApp/` (the CI
workflows assume that layout; if `TelegramStorageApp` becomes the repo root instead, move `.github/`
into it and remove the `working-directory` / path prefixes in the workflows).

```bash
git init
git add .
git commit -m "Initial commit: Telegram Storage Android app"
git remote add origin https://github.com/<your-username>/<repo-name>.git
git branch -M main
git push -u origin main
```

## First run

On first launch, go to **Settings** and enter your `api_id`, `api_hash`, and
phone number, then log in with the SMS code. Get `api_id`/`api_hash` from
https://my.telegram.org → API Development Tools.

After that, use **Settings → Set up category channels** to create the Telegram broadcast channel for each
category (they are also created on the first upload), then tap **Upload** on Home, or share files to the app
from the gallery or a file manager.


## Project layout

```
app/src/main/
├── AndroidManifest.xml
├── java/com/example/telegramstorage/
│   ├── TelegramStorageApplication.kt   (Hilt entry point)
│   ├── api/
│   │   ├── TdError.kt                  (TDLib error model)
│   │   ├── TdTransport.kt              (typed transport abstraction + suspend helper)
│   │   ├── KeyVault.kt, CredentialVault.kt (key/credential logic, unit-tested)
│   │   ├── DatabaseKeyStore.kt, CredentialStore.kt (Android wiring for the two above)
│   │   ├── TdlibClient.kt              (creates the tdlib-java Client; passes TdApi objects through unchanged)
│   │   └── AuthService.kt              (TDLib auth state machine)
│   ├── data/
│   │   ├── TelegramFile.kt             (Room entity + FileCategory/FileStatus)
│   │   ├── TelegramFileDao.kt
│   │   ├── AppDatabase.kt              (Room schema + migrations; the instance comes from Hilt)
│   │   ├── SendAndAwaitDelivery.kt     (send + wait for confirmation, unit-tested)
│   │   └── TelegramRepository.kt       (local DB + TDLib remote ops)
│   ├── upload/
│   │   ├── UploadQueue.kt              (Room-backed queue; Share-sheet files are copied to a private inbox)
│   │   └── UploadWorker.kt             (foreground WorkManager job that drains the queue)
│   ├── net/
│   │   └── NetworkPolicy.kt            (Wi-Fi-only rule)
│   ├── backup/
│   │   ├── AutoBackup.kt               (WorkManager auto backup)
│   │   └── BackupPolicy.kt             (retry / give-up / back-off rules, unit-tested)
│   ├── di/
│   │   └── AppModule.kt                (Hilt modules)
│   └── ui/
│       ├── onboarding/                 (first-launch intro, shown once; see docs/motion-haptics-audit.md)
│       ├── auth/                       (LoginActivity, AuthViewModel)
│       ├── main/                       (MainActivity, CategoryViewModel, SearchViewModel, CategoryFragment + FileAdapter)
│       ├── upload/                     (UploadActivity: picker and Share-sheet target)
│       ├── storage/                    (StorageActivity)
│       ├── settings/                   (SettingsActivity)
│       └── detail/                     (FileDetailActivity)
├── res/                                (layouts, values, drawables, menu, xml configs)
└── jniLibs/                            (TDLib native .so per ABI — if not using tdlib-java AAR)
```

## TDLib API usage

The app calls TDLib through the binding's own typed classes (`TdApi.SendMessage`, `TdApi.GetChatHistory`, ...).
A request names its result type, so `transport.sendRequest(TdApi.GetMe())` returns a `TdApi.User` with no
casting, and a misspelled field or a field a TDLib upgrade removed fails at compile time. The binding package
is `org.drinkless.tdlib`; if the dependency you vendor uses another package, change the `org.drinkless.tdlib`
imports (`TdTransport`, `TdlibClient`, `AuthService`, `TelegramRepository`, `SendAndAwaitDelivery`,
`MessageContent` and the tests).

## Local database and migrations

The Telegram channels are the source of truth; the Room database is a cache plus a few device-local records.
`AppModule` builds the database with `fallbackToDestructiveMigration()` **on purpose**: if a schema bump ever
ships without a migration the table is wiped and the next pull-to-refresh re-imports every file from the
channels. Still lost in that case, because it only lived locally: queued uploads in `pending_uploads`, the
saved-download paths, and the content hashes used for duplicate detection (re-picking an older file would
upload it again). Write a real `Migration` for any change that would hurt (see `AppDatabase`).

## Upload pipeline

The upload worker prepares the next queued file (copy + SHA-256, duplicate check, preview) while the
current one is on the wire, for files up to 300 MB; the send itself stays one at a time
(`uploadMutex`) and re-checks for duplicates under the lock. Each upload logs its timings under the
`UploadTiming` tag.

## Sync behaviour

- Pull-to-refresh imports incrementally: the newest synced message id is remembered per
  channel and only newer messages are fetched. The first sync has no page cap, so channels
  with more than 5,000 files import fully (an interrupted import resumes next refresh).
- Deleted-message detection is a rolling check of 300 files per refresh (3 requests),
  continuing where the last refresh stopped, instead of re-checking every file each time.
- Category lists use Paging 3 + Room, so only the visible window is held in memory.

## Known limitations

- **File size**: Telegram user limit is 2 GB per file (4 GB with Premium).
- **Channels**: they are created automatically (Settings > "Set up category channels", or on first
  upload), or you can point a category at a channel you already own (Settings > "Use an existing
  channel", administrator rights needed). Switching drops the old channel's rows from the local list
  only; the files stay in Telegram.
- **Delete**: from the file detail screen, or long-press files in a list to select several and delete them together. A copy already saved to Downloads is kept.
- **Move** between categories: long-press files, "Move to…". Telegram cannot move a message between
  channels, so each file is copied to the other channel and the original is deleted afterwards.
  **No rename** (Telegram cannot rename a document).
- **Viewing**: tap the big preview on the file screen for the in-app viewer (zoomable photos; videos
  play with the system player once fully downloaded, there is no streaming from an offset). Other
  files, and "Open", use external apps.
- **Local database**: a missing migration wipes the local list (see "Local database and migrations").
- **APK size**: TDLib adds ~10–25 MB.

## Security notes

- **App lock** (Settings > Security): off by default. It asks for fingerprint or face, with the phone's own
  PIN / pattern / password as the fallback (the app keeps no PIN of its own), so it cannot be turned on if the
  phone has no screen lock. "Lock after": right away, 30 seconds, 1 minute or 5 minutes. It hooks every
  activity (icon, share sheet, shortcuts); Back on the lock screen goes to the home screen. Uploads and auto
  backup keep running while locked, and upload notifications hide file names. "Hide preview in recents"
  blanks the app in the recent-apps list (this also blocks screenshots). Returning from the file picker or a
  permission screen does not lock (`AppLock.expectReturn()` before opening one; rules in `LockPolicy`).
  It is a gate on the app's screens, not encryption: the stored data is protected by the Keystore keys below.
- `api_id` / `api_hash` are entered at runtime (never hardcoded) and saved encrypted
  with an AES-256-GCM key held in the Android Keystore (`CredentialStore`); older
  plain-text copies are migrated and deleted on first launch. The phone number is not stored.
- TDLib's local database is encrypted with a random key that is itself Keystore-wrapped
  (`DatabaseKeyStore`), and lives in app-private storage.
- No cleartext network exception is configured: TDLib's sockets bypass Android's network
  security config, so one would only weaken the rest of the app.
- Telegram cloud chats are not end-to-end encrypted; files are readable by Telegram.
- Logging in as your personal account means uploaded files appear in your
  Telegram channels and count against your Telegram storage.

## Troubleshooting

- "No channel set up for X" → create the category channel first (Settings).
- TDLib `authorizationStateWaitTdlibParameters` loop → confirm api_id/api_hash
  were saved and TDLib native libs are present.
- Uploads fail silently → check TDLib is authorized (`AuthReady`) and the
  account is creator/admin of the target channel.
