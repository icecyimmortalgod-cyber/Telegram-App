# Track D — Setup and unlock screens

## Done
- Replaced `VaultSetupActivity` and `VaultUnlockActivity` with Hilt-injected, ViewBinding screens.
- Both screens call `secureVaultWindow()` before setting their content view.
- Setup validates the minimum passphrase length and confirmation, calls `VaultKeyManager.setUp`, shows the recovery code once in the UI, and requires the user to confirm saving it before returning `RESULT_OK`.
- No clipboard, share, or intent-based recovery-code handling was added.
- Unlock supports strong biometric prompt and passphrase, displays panic mode, and handles every `UnlockResult` variant.
- Added pure Kotlin validation and JVM tests.

## Not verified
- Android compilation and JVM test execution could not run because the Gradle wrapper distribution was not cached and network access to `services.gradle.org` was unavailable.

## Integrator notes
- The activities expect the existing Hilt binding for `VaultKeyManager`.
- Recovery code is deliberately not persisted across process/activity recreation; if the setup activity is destroyed before confirmation, the one-time code cannot be shown again. Consider an explicit product recovery/restart policy before release; do not store it in a Bundle or preferences.


---

# Track E — Vault browser and Protect switch

## Done
- Replaced `VaultBrowserActivity`; it routes to setup/unlock for results according to the current lock state, observes `VaultStore`, displays file name/size/date/category and available thumbnails, opens the secure viewer, and offers long-press deletion through `VaultFileService.remove`.
- Calls `secureVaultWindow()` and `finishWhenVaultLeavesUnlocked`.
- Added reusable `VaultProtectSwitch` with `isProtectChecked` and a change listener.
- Added `moveExistingFileIntoVault(...)`, an application-entry-point helper that invokes the injected `VaultFileService.protect`; `hideOriginal` defaults to true.

## Not verified
- Android compilation and tests could not run because the Gradle wrapper distribution was not cached and network access to `services.gradle.org` was unavailable.

## Integrator notes
- `VaultMoveEntryPoint` expects `VaultFileService` to be available in the Hilt SingletonComponent (as in the Step 0 module).
- The upload screen must explicitly read the switch and call `VaultFileService.protect` for protected uploads; this track intentionally does not edit `UploadActivity`.
- `moveExistingFileIntoVault` expects the caller to supply the selected content Uri, category and display name. Original removal is delegated to the service and should happen only after verified upload.


---

# Track F — Secure viewer

## Done
- Replaced `VaultViewerActivity`; reads `VaultRoutes.EXTRA_ENTRY_ID`, obtains metadata from `VaultStore`, and opens content only through `VaultFileService.openDecrypted`.
- Images are decoded into memory and displayed using the existing zoom image view.
- PDFs render the first page using a `VaultTempFiles` temporary file; videos use a temporary file and `VideoView`.
- Calls `secureVaultWindow()` before setting content, and `finishWhenVaultLeavesUnlocked` while active.
- On backgrounding, replaces visible content with a lock screen, stops video, recycles the in-memory bitmap, locks the key manager and wipes temporary files. No share/export/open-with actions are provided.
- Tamper failures receive a dedicated security warning.

## Not verified
- Android compilation and device playback/PDF rendering could not be tested because the Gradle wrapper distribution was not cached and network access to `services.gradle.org` was unavailable.

## Integrator notes
- PDF preview is limited to the first page; video support depends on Android media codec/device support.
- The `VaultTempFiles` binding must point to the real wipe-on-delete implementation before release. The Step 0 fake is not secure and only deletes files.
- The viewer wipes all registered vault temp files on exit/background, matching the shared temp-file contract.
