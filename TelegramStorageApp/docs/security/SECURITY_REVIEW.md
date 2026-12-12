# Security review — Android application

Date: 2026-11-27  
Scope: `TelegramStorageApp` Android client, TDLib integration, Vault, Room metadata database, Gradle configuration, Android manifest and repository contents.

## Executive result

**Status: NOT YET RELEASE-READY: the SQLCipher code is written but has not been compiled or run.** Static checks confirm several protections and this patch adds HTTPS policy, input validation, safer logging, tighter internal FileProvider scope, environment-only release signing secrets, dependency automation, and CI secret scanning. The Room metadata database is now opened through SQLCipher (v1.4.2) with a random 256-bit key wrapped by the Android Keystore, and an existing plaintext `telegram_storage.db` is migrated once and wiped. That code has NOT been compiled or run on a device yet; the encrypted-database release blocker stays open until `./gradlew testDebugUnitTest` and `EncryptedDatabaseMigrationTest` (instrumented) pass and an upgrade from a real v1.4.1 install is checked by hand. The TDLib database is separately encrypted with its own key.

## Checklist

| Requested control | Result | Evidence / action |
|---|---|---|
| Proper authentication | PARTIAL / PRESENT | Telegram phone/code/2FA authentication is handled by TDLib. App lock uses Android biometric/device credential. Vault has separate passphrase/recovery unlock. No custom server identity provider exists. |
| Hide API keys | PASS (static review) | Telegram API ID/hash are stored as an AES-GCM blob wrapped by Android Keystore. No hardcoded credential or local signing-key file was found in the project tree. |
| Secure database | IMPLEMENTED, UNVERIFIED | Room `telegram_storage_enc.db` uses SQLCipher (`sqlcipher-android` 4.6.1) with a random 256-bit key wrapped by Android Keystore (`RoomDatabaseKeyStore`). `EncryptedDatabase.open` migrates the old plaintext file once (Room upgrade, row copy in one transaction, row-count and integrity check, header check, then overwrite + delete). If migration fails the plaintext file is still wiped and the app starts empty and refills from the channels. TDLib's own database keeps its separate key. Needs compile + device test. |
| Enforce HTTPS | PASS (Android platform policy) | `usesCleartextTraffic=false` and a network security config deny cleartext and trust system certificates only. TDLib has its own network stack; this manifest policy does not independently prove its TLS behavior. |
| Hash password | PASS for Vault KDF; N/A for Telegram password | Vault uses PBKDF2-HMAC-SHA256 with 600,000 iterations and per-vault salt. Telegram cloud password is handled by Telegram/TDLib and is not stored by this app. App lock delegates to Android device credentials. |
| Validate forms | PASS (new validation + tests authored) | API ID must be a positive integer; API hash must be 32 hex chars; phone/code lengths and characters checked; Telegram password is not trimmed or transformed. |
| Protect against XSS | NOT APPLICABLE TO CURRENT CLIENT | No WebView, JavaScript bridge, or HTML rendering API found in Kotlin source. If a web dashboard/backend is added, reassess. |
| Log/monitor suspicious activity | PARTIAL / PRESENT | Vault failed attempts store count/timestamps and send a Saved Messages alert containing only attempt number and timestamp. App logs were changed to avoid file names, content URIs, and exception stack traces. No central monitoring service exists. |
| Lock down admin router | NOT APPLICABLE | No admin router or web server route exists in this Android client. |
| Parameterized queries | PASS (static review) | Room `@Query` methods use bound parameters. Dynamic list queries pass values via `SimpleSQLiteQuery(sql, args)`; dynamic sort clauses are selected from fixed code constants. |
| Check environment variables | PASS / PARTIAL | Release signing values now come only from `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD` environment variables; Gradle fails if a supplied keystore path or required value is missing. No `.env`, keystore, PEM, P12 or PFX files were found. GitHub secrets still need to be configured by the owner. |
| Restrict CORS | NOT APPLICABLE | No browser-facing API server or CORS middleware exists in this client. |
| Add security headers | NOT APPLICABLE | HTTP response headers are configured by a web server, which is not part of this repository. Android network security policy is configured separately. |
| Secure session cookies | NOT APPLICABLE | The app does not manage browser cookies or web sessions. TDLib manages Telegram authorization. |
| CSRF protection | NOT APPLICABLE | No cookie-authenticated browser forms or server mutation endpoints exist in this repository. |
| Disable production debug mode | PASS (configuration) | Release build explicitly sets `debuggable=false`, enables R8 minification and resource shrinking. Actual merged-manifest verification requires a successful release build. |
| Update vulnerable dependencies | PARTIAL | Dependabot weekly Gradle and GitHub Actions updates and a high-severity PR dependency-review gate were added. A resolved dependency/SCA scan has not run; do not treat current pinned versions as vulnerability-cleared. |
| Remove unused packages | NOT VERIFIED | Cannot safely remove dependencies without a successful Gradle dependency graph/build and usage analysis. No package was removed speculatively. |
| Check exposed files | PARTIAL | Internal FileProvider exposure was narrowed to `files/shared_inbox/`. App-specific external files remain broadly exposed to the provider for compatibility with pre-Android-10 saved-file paths. Grants remain required. Review this before release. |
| Revoke/replace compromised keys | NOT INDICATED / OWNER ACTION IF COMPROMISED | No committed API credential or private signing key was found. No evidence establishes that any live key is compromised, so no user data keys were rotated. If a key was exposed outside this repo, revoke/rotate it at its issuing service and migrate/re-encrypt dependent data. |
| Thorough security review | PARTIAL | Static source/configuration review performed. Independent cryptographic review, resolved dependency scan, Android build, runtime/device tests and SQLCipher migration remain outstanding. |

## Changes in this patch

- Added `app/src/main/res/xml/network_security_config.xml` and disabled cleartext traffic in the manifest.
- Explicitly disabled `debuggable` for the release build; R8 was already enabled.
- Narrowed internal FileProvider access to the upload staging directory.
- Added validation for Telegram API ID/hash, phone number, login code and password input.
- Added JVM tests for those validation rules.
- Removed file names, content URIs and exception stack traces from selected logs; upload timing is debug-only and excludes file names.
- Changed release signing to environment variables only and added fail-fast checks.
- Added Dependabot, GitHub secret scanning and dependency-review workflows; added a CI static security-preflight job that intentionally blocks while the Room database is not encrypted.
- Added `scripts/security-preflight.py` for repeatable static configuration checks.
- v1.4.2 / versionCode 7: SQLCipher-encrypted Room database (`EncryptedDatabase`, `RoomDatabaseKeyStore`, `SqlCipherSupport`), one-time plaintext migration, R8 keep rules, JVM tests (`SqlCipherSupportTest`) and an instrumented migration test (`EncryptedDatabaseMigrationTest`); preflight now checks the integration instead of blocking.

## Test results

- `scripts/security-preflight.py`: 12 checks passed; 1 intentional release blocker (Room DB encryption).
- XML parser: all 114 Android XML files parsed.
- YAML parser: Dependabot and all GitHub workflow YAML files parsed.
- Kotlin compiler: `AuthInputValidation.kt` compiled in isolation.
- Full Android Gradle build, lint, unit tests, R8 build and instrumentation tests: NOT RUN; this environment has no Android SDK/Gradle distribution available.
- No live-device tests or independent penetration test were performed.

## Release blockers / next work

1. Verify the SQLCipher migration: build, run `SqlCipherSupportTest` and `EncryptedDatabaseMigrationTest`, then update a real v1.4.1 install in place and confirm files and queued uploads survive; check the release APK for 16 KB page alignment and the size increase from the SQLCipher native libraries.
2. Narrow the external-files FileProvider root by migrating legacy app-specific downloads to a dedicated subdirectory and testing share/open compatibility.
3. Run a resolved dependency vulnerability scan and remove unused dependencies only after the Gradle graph/build succeeds.
4. Run `./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease` and instrumented Room migration tests on Android CI.
5. Test login, Vault unlock/recovery, panic, upload/download, file sharing and update-from-existing-install on physical Android devices.
6. Have an independent reviewer assess Vault key derivation, wrapping, recovery, remote lock and panic behavior before storing sensitive data.

## Web controls if a backend is added later

CORS allowlists, CSRF tokens, secure/HttpOnly/SameSite cookies, response security headers, admin-route authorization, and server-side XSS/output encoding must be implemented and tested in that backend. They cannot be meaningfully enabled from this Android-only repository.
