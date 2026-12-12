# Requests for changes to frozen files

Tracks add entries here instead of editing `VaultContracts.kt`, the manifest, shared resources or any
file they do not own. The integration step reads this file and applies what is needed.

Format (copy this block for each request):

```
## [Track X] short title
- File: path of the frozen file
- Need: what has to change
- Why: what is blocked without it
- Proposed text: the exact lines to add or replace
- Workaround used meanwhile: ...
```

---

(no requests yet)

## [Track B] Way to turn biometric unlock back on (after a panic, or if it was skipped)
- File: `pkg/vault/VaultContracts.kt` (interface `VaultKeyManager`)
- Need: one more method, so a screen can re-create the biometric unlock key while the vault is UNLOCKED.
- Why: `panic` destroys the biometric key (contract) and Track B keeps it revoked for good, because silently
  re-arming it would undo the panic. With no way to opt back in, the only route to fingerprint unlock again is
  creating a new vault. (A new fingerprint enrollment and "enrolled after setup" ARE handled without this: the
  next passphrase unlock re-arms them. Panic is the only case that needs the explicit method.)
- Proposed text (add to `VaultKeyManager`):
  ```kotlin
  /**
   * While UNLOCKED: create a fresh biometric unlock key, also after a panic. Returns false if the vault is
   * not UNLOCKED, no STRONG biometric is enrolled, or the key could not be created.
   */
  suspend fun enableBiometric(): Boolean
  ```
  (`FakeVaultKeyManager` would set `biometricKeyAlive = true` and return `isSetUp()`.)
- Workaround used meanwhile: none needed for Release 2. `VaultKeyCore` keeps a `FLAG_BIOMETRIC_REVOKED` in the
  header; `enableBiometric()` would clear it and call the existing `rearmBiometricIfNeeded`. About 15 lines.
