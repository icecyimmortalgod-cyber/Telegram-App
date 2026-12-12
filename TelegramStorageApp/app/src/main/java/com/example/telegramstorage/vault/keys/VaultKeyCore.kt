package com.example.telegramstorage.vault.keys

import com.example.telegramstorage.vault.SetupResult
import com.example.telegramstorage.vault.UnlockResult
import com.example.telegramstorage.vault.VaultKey
import com.example.telegramstorage.vault.VaultLockState
import com.example.telegramstorage.vault.VaultPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import com.example.telegramstorage.vault.nativecore.NativeVaultCore
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/**
 * All the logic of the key layer, with no android.* types, so it runs in JVM unit tests. The Android
 * pieces (Keystore device secret, biometric key, file location) come in as interfaces.
 *
 * Threading: all Rust FFI KDF, Keystore, and disk I/O run on [workDispatcher] ([Dispatchers.IO]).
 * State changes happen under [stateLock] only, and that lock is NEVER held across disk or Keystore
 * I/O so [lock] and [panic] are always immediate. [ioLock] serializes header file writes.
 */
internal class VaultKeyCore(
    private val headerStore: HeaderStore,
    private val deviceSecret: DeviceSecret,
    private val biometric: BiometricGateway,
    private val random: SecureRandom? = null,
    private val kdfIterations: Int = VaultKeyConfig.PBKDF2_ITERATIONS,
    private val workDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val useArgon2id: Boolean = false,
) {
    private val stateLock = Any()
    private val ioLock = Any()
    private var header: VaultKeyHeader? = null
    private var damaged = false
    private var key: VaultKey? = null
    private var epoch = 0L
    private val setUpRunning = AtomicBoolean(false)

    private val _state: MutableStateFlow<VaultLockState>
    val state: StateFlow<VaultLockState> get() = _state.asStateFlow()

    init {
        var initial = VaultLockState.NOT_SET_UP
        if (headerStore.exists()) {
            initial = VaultLockState.LOCKED
            try {
                val loaded = VaultKeyHeader.decode(headerStore.load())
                header = loaded
                if (loaded.panicked) initial = VaultLockState.PANICKED
            } catch (e: IOException) {
                // Present but unreadable. Still "set up": offering a fresh setUp would orphan the real vault.
                damaged = true
            }
        }
        _state = MutableStateFlow(initial)
    }

    fun isSetUp(): Boolean = _state.value != VaultLockState.NOT_SET_UP

    fun biometricAvailable(): Boolean {
        val h = synchronized(stateLock) { header } ?: return false
        if (h.biometricRevoked || h.wrapBiometric.isEmpty()) return false
        return biometric.isStrongEnrolled() && biometric.isKeyUsable()
    }

    fun currentKey(): VaultKey? = synchronized(stateLock) {
        key?.takeIf { _state.value == VaultLockState.UNLOCKED && !it.isWiped }
    }

    /** Wipes the key (and with it the one instance handed out) and invalidates in-flight unlocks. */
    fun lock() {
        synchronized(stateLock) {
            epoch++
            key?.wipe()
            key = null
            if (_state.value == VaultLockState.UNLOCKED) _state.value = VaultLockState.LOCKED
        }
    }

    // ---- Set up ---------------------------------------------------------------------------

    suspend fun setUp(passphrase: CharArray): SetupResult {
        if (isSetUp()) return SetupResult.AlreadySetUp
        if (passphrase.size < VaultPolicy.MIN_PASSPHRASE_LENGTH) {
            return SetupResult.Failure("Passphrase must be at least ${VaultPolicy.MIN_PASSPHRASE_LENGTH} characters")
        }
        if (!setUpRunning.compareAndSet(false, true)) return SetupResult.Failure("Setup is already running")
        val passphraseBytes = KeyBytes.utf8(passphrase) // our own copy; the caller zeroes theirs
        val startEpoch = synchronized(stateLock) { epoch }
        try {
            return withContext(workDispatcher) { doSetUp(passphraseBytes, startEpoch) }
        } finally {
            passphraseBytes.fill(0)
            setUpRunning.set(false)
        }
    }

    private suspend fun doSetUp(passphraseBytes: ByteArray, startEpoch: Long): SetupResult {
        val vaultKeyBytes = randomBytes(VaultPolicy.KEY_BYTES)
        var passphraseWrapKey: ByteArray? = null
        var recoveryWrapKey: ByteArray? = null
        var deviceSecretCreated = false
        var biometricKeyCreated = false
        var headerWritten = false
        var committed = false
        try {
            val salt = randomBytes(VaultKeyConfig.SALT_BYTES)
            val recoverySalt = randomBytes(VaultKeyConfig.SALT_BYTES)
            val recoveryCode = RecoveryCode.generate(random)

            deviceSecret.create()
            deviceSecretCreated = true
            val headerVersion = if (useArgon2id) VaultKeyHeader.VERSION_ARGON2ID else VaultKeyHeader.VERSION_PBKDF2
            val passAad = if (useArgon2id) {
                VaultKeyHeader.aadPassphraseArgon2id(
                    VaultKeyConfig.ARGON2_M_COST_KIB,
                    VaultKeyConfig.ARGON2_T_COST,
                    VaultKeyConfig.ARGON2_P_COST,
                    salt,
                )
            } else {
                VaultKeyHeader.aadPassphrase(kdfIterations, salt)
            }
            passphraseWrapKey = if (useArgon2id) {
                deriveArgon2idPassphraseKey(
                    passphraseBytes,
                    salt,
                    VaultKeyConfig.ARGON2_M_COST_KIB,
                    VaultKeyConfig.ARGON2_T_COST,
                    VaultKeyConfig.ARGON2_P_COST,
                )
            } else {
                derivePbkdf2PassphraseKey(passphraseBytes, salt, kdfIterations)
            }
            currentCoroutineContext().ensureActive()
            val wrapPassphrase = KeyWrap.seal(
                passphraseWrapKey,
                vaultKeyBytes,
                passAad,
                random,
            )

            recoveryWrapKey = RecoveryCode.deriveKey(recoveryCode, recoverySalt)
                ?: return SetupResult.Failure("Could not create the vault on this phone")
            val wrapRecovery = KeyWrap.seal(
                recoveryWrapKey,
                vaultKeyBytes,
                VaultKeyHeader.aadRecovery(recoverySalt),
                random,
            )

            var wrapBiometric = ByteArray(0)
            if (biometric.isStrongEnrolled()) {
                try {
                    biometricKeyCreated = true
                    wrapBiometric = biometric.createKeyAndWrap(vaultKeyBytes)
                } catch (e: Exception) {
                    // Biometric is optional: the vault works with the passphrase alone.
                    biometric.deleteKey()
                    biometricKeyCreated = false
                    wrapBiometric = ByteArray(0)
                }
            }

            val callerContext = currentCoroutineContext()
            callerContext.ensureActive()
            val newHeader = VaultKeyHeader(
                flags = 0,
                iterations = kdfIterations,
                salt = salt,
                wrapPassphrase = wrapPassphrase,
                recoverySalt = recoverySalt,
                wrapRecovery = wrapRecovery,
                wrapBiometric = wrapBiometric,
                version = headerVersion,
                argon2MemoryKib = VaultKeyConfig.ARGON2_M_COST_KIB,
                argon2TimeCost = VaultKeyConfig.ARGON2_T_COST,
                argon2Parallelism = VaultKeyConfig.ARGON2_P_COST,
            )
            val encoded = newHeader.encode()

            synchronized(ioLock) {
                if (synchronized(stateLock) { epoch != startEpoch }) {
                    return SetupResult.Failure("Setup was interrupted")
                }
                callerContext.ensureActive()
                headerStore.save(encoded)
                headerWritten = true
                synchronized(stateLock) {
                    if (epoch != startEpoch) return SetupResult.Failure("Setup was interrupted")
                    header = newHeader
                    damaged = false
                    key?.wipe()
                    key = VaultKey(vaultKeyBytes) // VaultKey keeps its own copy
                    _state.value = VaultLockState.UNLOCKED
                    committed = true
                }
            }
            return SetupResult.Success(recoveryCode)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return SetupResult.Failure("Could not create the vault on this phone")
        } finally {
            KeyBytes.wipe(vaultKeyBytes, passphraseWrapKey, recoveryWrapKey)
            if (!committed) {
                // Leave nothing half-made behind if setup failed or was cancelled.
                if (headerWritten) runCatching { headerStore.delete() }
                if (deviceSecretCreated) deviceSecret.destroy()
                if (biometricKeyCreated) biometric.deleteKey()
            }
        }
    }

    // ---- Unlock ---------------------------------------------------------------------------

    suspend fun unlockWithPassphrase(passphrase: CharArray): UnlockResult {
        if (!isSetUp()) return UnlockResult.NotSetUp
        val (current, startEpoch) = synchronized(stateLock) { header to epoch }
        if (current == null) return UnlockResult.Failure("The vault data on this phone is damaged")
        val passphraseBytes = KeyBytes.utf8(passphrase)
        try {
            return withContext(workDispatcher) { attemptPassphrase(current, passphraseBytes, startEpoch) }
        } finally {
            passphraseBytes.fill(0)
        }
    }

    private fun attemptPassphrase(current: VaultKeyHeader, passphraseBytes: ByteArray, startEpoch: Long): UnlockResult {
        var passphraseWrapKey: ByteArray? = null
        var vaultKeyBytes: ByteArray? = null
        try {
            if (current.deviceSecretWiped || !deviceSecret.exists()) return restoreNeeded()
            passphraseWrapKey = derivePassphraseKeyForHeader(passphraseBytes, current)
            vaultKeyBytes = try {
                KeyWrap.open(passphraseWrapKey, current.wrapPassphrase, current.aadPassphrase())
            } catch (e: KeyWrapAuthException) {
                return UnlockResult.WrongPassphrase
            }
            val unlockedBytes = vaultKeyBytes ?: return UnlockResult.Failure("The vault data on this phone is damaged")
            if (unlockedBytes.size != VaultPolicy.KEY_BYTES) return UnlockResult.Failure("The vault data on this phone is damaged")
            if (!commitUnlock(unlockedBytes, startEpoch)) return interrupted()
            housekeepingAfterPassphraseUnlock(unlockedBytes, startEpoch)
            return UnlockResult.Success
        } catch (e: DeviceSecretMissingException) {
            return restoreNeeded()
        } catch (e: DeviceSecretErrorException) {
            return UnlockResult.Failure("Keystore temporarily unavailable. Try again.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return UnlockResult.Failure("Unlock failed")
        } finally {
            KeyBytes.wipe(passphraseWrapKey, vaultKeyBytes)
        }
    }

    /**
     * Re-wraps the existing master [VaultKey] under a new passphrase and fresh salt without touching
     * any file keys or re-encrypting stored files.
     */
    suspend fun changePassphrase(currentPassphrase: CharArray, newPassphrase: CharArray): UnlockResult {
        if (!isSetUp()) return UnlockResult.NotSetUp
        if (newPassphrase.size < VaultPolicy.MIN_PASSPHRASE_LENGTH) {
            return UnlockResult.Failure("New passphrase must be at least ${VaultPolicy.MIN_PASSPHRASE_LENGTH} characters")
        }
        val (current, startEpoch) = synchronized(stateLock) { header to epoch }
        if (current == null) return UnlockResult.Failure("The vault data on this phone is damaged")
        val currentBytes = KeyBytes.utf8(currentPassphrase)
        val newBytes = KeyBytes.utf8(newPassphrase)
        try {
            return withContext(workDispatcher) {
                var currentWrapKey: ByteArray? = null
                var newWrapKey: ByteArray? = null
                var vaultKeyBytes: ByteArray? = null
                try {
                    if (current.deviceSecretWiped || !deviceSecret.exists()) return@withContext restoreNeeded()
                    currentWrapKey = derivePassphraseKeyForHeader(currentBytes, current)
                    vaultKeyBytes = try {
                        KeyWrap.open(currentWrapKey, current.wrapPassphrase, current.aadPassphrase())
                    } catch (_: KeyWrapAuthException) {
                        return@withContext UnlockResult.WrongPassphrase
                    }
                    val unwrapped = vaultKeyBytes ?: return@withContext UnlockResult.Failure("The vault data on this phone is damaged")
                    if (unwrapped.size != VaultPolicy.KEY_BYTES) return@withContext UnlockResult.Failure("The vault data on this phone is damaged")
                    val newSalt = randomBytes(VaultKeyConfig.SALT_BYTES)
                    val upgradeToArgon2 = useArgon2id || current.usesArgon2id
                    val newIterations = maxOf(current.iterations, kdfIterations)
                    val newAad = if (upgradeToArgon2) {
                        VaultKeyHeader.aadPassphraseArgon2id(
                            VaultKeyConfig.ARGON2_M_COST_KIB,
                            VaultKeyConfig.ARGON2_T_COST,
                            VaultKeyConfig.ARGON2_P_COST,
                            newSalt,
                        )
                    } else {
                        VaultKeyHeader.aadPassphrase(newIterations, newSalt)
                    }
                    newWrapKey = if (upgradeToArgon2) {
                        deriveArgon2idPassphraseKey(
                            newBytes,
                            newSalt,
                            VaultKeyConfig.ARGON2_M_COST_KIB,
                            VaultKeyConfig.ARGON2_T_COST,
                            VaultKeyConfig.ARGON2_P_COST,
                        )
                    } else {
                        derivePbkdf2PassphraseKey(newBytes, newSalt, newIterations)
                    }
                    val newWrapPassphrase = KeyWrap.seal(
                        newWrapKey,
                        unwrapped,
                        newAad,
                        random,
                    )
                    val saved = updateHeader(startEpoch) { h ->
                        h.copy(
                            iterations = newIterations,
                            salt = newSalt,
                            wrapPassphrase = newWrapPassphrase,
                            version = if (upgradeToArgon2) VaultKeyHeader.VERSION_ARGON2ID else VaultKeyHeader.VERSION_PBKDF2,
                            argon2MemoryKib = VaultKeyConfig.ARGON2_M_COST_KIB,
                            argon2TimeCost = VaultKeyConfig.ARGON2_T_COST,
                            argon2Parallelism = VaultKeyConfig.ARGON2_P_COST,
                        )
                    }
                    if (!saved) return@withContext interrupted()
                    UnlockResult.Success
                } catch (_: DeviceSecretMissingException) {
                    restoreNeeded()
                } catch (_: DeviceSecretErrorException) {
                    UnlockResult.Failure("Keystore temporarily unavailable. Try again.")
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    UnlockResult.Failure("Could not update the passphrase")
                } finally {
                    KeyBytes.wipe(currentWrapKey, newWrapKey, vaultKeyBytes)
                }
            }
        } finally {
            KeyBytes.wipe(currentBytes, newBytes)
        }
    }

    /**
     * [unwrap] shows the system prompt and returns what came out (the Android class binds the
     * activity). Keeping it a parameter lets the tests drive this without an Activity.
     */
    suspend fun unlockWithBiometric(unwrap: suspend (wrapped: ByteArray) -> BiometricUnwrap): UnlockResult {
        if (!isSetUp()) return UnlockResult.NotSetUp
        val (current, startEpoch) = synchronized(stateLock) { header to epoch }
        if (current == null) return UnlockResult.Failure("The vault data on this phone is damaged")
        if (current.biometricRevoked || current.wrapBiometric.isEmpty()) return UnlockResult.BiometricUnavailable
        val ready = withContext(workDispatcher) { biometric.isStrongEnrolled() }
        if (!ready) return UnlockResult.BiometricUnavailable

        return when (val outcome = unwrap(current.wrapBiometric)) {
            is BiometricUnwrap.Success -> {
                val secret = outcome.secret
                try {
                    when {
                        secret.size != VaultPolicy.KEY_BYTES -> UnlockResult.Failure("Biometric unlock failed")
                        !commitUnlock(secret, startEpoch) -> interrupted()
                        else -> UnlockResult.Success
                    }
                } finally {
                    secret.fill(0)
                }
            }
            BiometricUnwrap.Cancelled -> UnlockResult.Cancelled
            BiometricUnwrap.Unavailable -> UnlockResult.BiometricUnavailable
            BiometricUnwrap.KeyInvalidated -> {
                withContext(NonCancellable + workDispatcher) { dropBiometric(startEpoch) }
                UnlockResult.BiometricUnavailable
            }
            is BiometricUnwrap.Failed -> UnlockResult.Failure(outcome.message)
        }
    }

    /** Installs the key unless a lock or panic happened since the unlock began. Copies [vaultKeyBytes]. */
    private fun commitUnlock(vaultKeyBytes: ByteArray, startEpoch: Long): Boolean = synchronized(stateLock) {
        if (epoch != startEpoch) return false
        val existing = key
        if (existing == null || existing.isWiped) key = VaultKey(vaultKeyBytes)
        _state.value = VaultLockState.UNLOCKED
        true
    }

    /** Returns the serialized wrapped-key header. It contains no plaintext key material. */
    fun exportRecoveryHeader(): ByteArray? = synchronized(ioLock) {
        if (!isSetUp()) null else runCatching { headerStore.load() }.getOrNull()
    }

    /**
     * Rebuilds the phone-bound passphrase wrap from the recovery wrap. This is intentionally a
     * two-secret operation: possession of the exported header alone is insufficient.
     */
    suspend fun restoreFromRecoveryHeader(
        exportedHeader: ByteArray,
        passphrase: CharArray,
        recoveryCode: CharArray,
    ): UnlockResult {
        if (passphrase.size < VaultPolicy.MIN_PASSPHRASE_LENGTH) {
            recoveryCode.fill('\u0000')
            return UnlockResult.Failure("Passphrase is too short")
        }
        val canRestore = synchronized(stateLock) {
            !isSetUp() || damaged || header?.deviceSecretWiped == true || !deviceSecret.exists()
        }
        if (!canRestore) {
            recoveryCode.fill('\u0000')
            return UnlockResult.Failure("This phone already has a working Vault. Restore is for a new phone or a hard-panic recovery.")
        }
        val passBytes = KeyBytes.utf8(passphrase)
        val startEpoch = synchronized(stateLock) { epoch }
        try {
            return withContext(workDispatcher) {
                var recoveryKey: ByteArray? = null
                var vaultBytes: ByteArray? = null
                var passKey: ByteArray? = null
                var createdDeviceSecret = false
                var committed = false
                try {
                    val old = VaultKeyHeader.decode(exportedHeader)
                    val derivedRecoveryKey = RecoveryCode.deriveKey(recoveryCode, old.recoverySalt)
                        ?: return@withContext UnlockResult.Failure("Recovery code is invalid")
                    recoveryKey = derivedRecoveryKey
                    vaultBytes = try {
                        KeyWrap.open(derivedRecoveryKey, old.wrapRecovery, old.aadRecovery())
                    } catch (_: KeyWrapAuthException) {
                        return@withContext UnlockResult.WrongPassphrase
                    }
                    val recoveredBytes = vaultBytes ?: return@withContext UnlockResult.Failure("Recovery bundle is damaged")
                    if (recoveredBytes.size != VaultPolicy.KEY_BYTES) return@withContext UnlockResult.Failure("Recovery bundle is damaged")
                    deviceSecret.create()
                    createdDeviceSecret = true
                    val newSalt = randomBytes(VaultKeyConfig.SALT_BYTES)
                    val restoreWithArgon2 = useArgon2id || old.usesArgon2id
                    val newIterations = maxOf(old.iterations, kdfIterations)
                    val newAad = if (restoreWithArgon2) {
                        VaultKeyHeader.aadPassphraseArgon2id(
                            VaultKeyConfig.ARGON2_M_COST_KIB,
                            VaultKeyConfig.ARGON2_T_COST,
                            VaultKeyConfig.ARGON2_P_COST,
                            newSalt,
                        )
                    } else {
                        VaultKeyHeader.aadPassphrase(newIterations, newSalt)
                    }
                    val derivedPassKey = if (restoreWithArgon2) {
                        deriveArgon2idPassphraseKey(
                            passBytes,
                            newSalt,
                            VaultKeyConfig.ARGON2_M_COST_KIB,
                            VaultKeyConfig.ARGON2_T_COST,
                            VaultKeyConfig.ARGON2_P_COST,
                        )
                    } else {
                        derivePbkdf2PassphraseKey(passBytes, newSalt, newIterations)
                    }
                    passKey = derivedPassKey
                    val newPassWrap = KeyWrap.seal(
                        derivedPassKey,
                        recoveredBytes,
                        newAad,
                        random,
                    )
                    val restored = VaultKeyHeader(
                        flags = old.flags and VaultKeyHeader.FLAG_PANICKED.inv() and VaultKeyHeader.FLAG_DEVICE_SECRET_WIPED.inv() and VaultKeyHeader.FLAG_BIOMETRIC_REVOKED.inv(),
                        iterations = newIterations,
                        salt = newSalt,
                        wrapPassphrase = newPassWrap,
                        recoverySalt = old.recoverySalt,
                        wrapRecovery = old.wrapRecovery,
                        wrapBiometric = ByteArray(0),
                        version = if (restoreWithArgon2) VaultKeyHeader.VERSION_ARGON2ID else VaultKeyHeader.VERSION_PBKDF2,
                        argon2MemoryKib = VaultKeyConfig.ARGON2_M_COST_KIB,
                        argon2TimeCost = VaultKeyConfig.ARGON2_T_COST,
                        argon2Parallelism = VaultKeyConfig.ARGON2_P_COST,
                    )
                    val encoded = restored.encode()
                    synchronized(ioLock) {
                        if (synchronized(stateLock) { epoch != startEpoch }) return@withContext interrupted()
                        headerStore.save(encoded)
                        synchronized(stateLock) {
                            if (epoch != startEpoch) return@withContext interrupted()
                            header = restored
                            damaged = false
                            key?.wipe()
                            key = VaultKey(recoveredBytes)
                            _state.value = VaultLockState.UNLOCKED
                            committed = true
                        }
                    }
                    runCatching { biometric.deleteKey() }
                    rearmBiometricIfNeeded(recoveredBytes, startEpoch)
                    UnlockResult.Success
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    UnlockResult.Failure("Could not restore this Vault on the new phone")
                } finally {
                    if (createdDeviceSecret && !committed) deviceSecret.destroy()
                    KeyBytes.wipe(passBytes, recoveryKey, vaultBytes, passKey)
                }
            }
        } finally {
            passBytes.fill(0)
            recoveryCode.fill('\u0000')
        }
    }

    // ---- Housekeeping after a passphrase unlock --------------------------------------------

    private fun housekeepingAfterPassphraseUnlock(vaultKeyBytes: ByteArray, startEpoch: Long) {
        try {
            updateHeader(startEpoch) { h -> if (h.panicked) h.copy(flags = h.flags and VaultKeyHeader.FLAG_PANICKED.inv()) else h }
            rearmBiometricIfNeeded(vaultKeyBytes, startEpoch)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Biometric simply stays unavailable; the passphrase still works.
        }
    }

    private fun rearmBiometricIfNeeded(vaultKeyBytes: ByteArray, startEpoch: Long) {
        val h = synchronized(stateLock) { header } ?: return
        if (h.biometricRevoked) return
        if (!biometric.isStrongEnrolled()) return
        if (h.wrapBiometric.isNotEmpty() && biometric.isKeyUsable()) return
        val wrapped = try {
            biometric.createKeyAndWrap(vaultKeyBytes)
        } catch (e: Exception) {
            biometric.deleteKey()
            return
        }
        var keep = false
        try {
            keep = updateHeader(startEpoch) { cur -> if (cur.biometricRevoked) cur else cur.copy(wrapBiometric = wrapped) } &&
                synchronized(stateLock) { header?.wrapBiometric?.contentEquals(wrapped) == true }
        } finally {
            if (!keep) biometric.deleteKey() // a lock/panic got in between, or the header could not be saved
        }
    }

    private fun dropBiometric(startEpoch: Long) {
        biometric.deleteKey()
        try {
            updateHeader(startEpoch) { h -> h.copy(wrapBiometric = ByteArray(0)) }
        } catch (e: IOException) {
            // The Keystore key is gone, so biometricAvailable() is false anyway.
        }
    }

    /** Applies [change] and saves outside [stateLock], only if no lock/panic happened since [startEpoch]. */
    private fun updateHeader(startEpoch: Long, change: (VaultKeyHeader) -> VaultKeyHeader): Boolean = synchronized(ioLock) {
        val updated = synchronized(stateLock) {
            val h = header ?: return false
            if (epoch != startEpoch) return false
            val next = change(h)
            if (next === h) return true
            next
        }
        val encoded = updated.encode()
        headerStore.save(encoded)
        synchronized(stateLock) {
            if (epoch != startEpoch) return false
            header = updated
        }
        true
    }

    // ---- Panic ---------------------------------------------------------------------------

    /**
     * Wipes the key at once and sets PANICKED, then destroys the biometric key (and the device secret
     * if [hard]) and records it on disk. Every step is attempted even if an earlier one fails, and it
     * never throws.
     */
    suspend fun panic(hard: Boolean) {
        withContext(NonCancellable + workDispatcher) {
            val wasSetUp = synchronized(stateLock) {
                epoch++ // refuses any unlock or setup that is still running
                key?.wipe()
                key = null
                val set = _state.value != VaultLockState.NOT_SET_UP
                if (set) _state.value = VaultLockState.PANICKED
                set
            }
            if (!wasSetUp) return@withContext
            runCatching { biometric.deleteKey() }
            if (hard) runCatching { deviceSecret.destroy() }
            runCatching {
                synchronized(ioLock) {
                    val updated = synchronized(stateLock) {
                        val h = header ?: return@synchronized null
                        var flags = h.flags or VaultKeyHeader.FLAG_PANICKED or VaultKeyHeader.FLAG_BIOMETRIC_REVOKED
                        if (hard) flags = flags or VaultKeyHeader.FLAG_DEVICE_SECRET_WIPED
                        val next = h.copy(flags = flags, wrapBiometric = ByteArray(0))
                        header = next // in memory first, so the state is right even if the disk write fails
                        next
                    }
                    if (updated != null) {
                        headerStore.save(updated.encode())
                    }
                }
            }
        }
    }

    // ---- Helpers ---------------------------------------------------------------------------

    private fun derivePassphraseKeyForHeader(passphraseBytes: ByteArray, h: VaultKeyHeader): ByteArray =
        if (h.usesArgon2id) {
            deriveArgon2idPassphraseKey(
                passphraseBytes,
                h.salt,
                h.argon2MemoryKib,
                h.argon2TimeCost,
                h.argon2Parallelism,
            )
        } else {
            derivePbkdf2PassphraseKey(passphraseBytes, h.salt, h.iterations)
        }

    /** Argon2id (64 MiB, t=3, p=4) in Rust, then bound to this phone via Keystore HMAC. */
    private fun deriveArgon2idPassphraseKey(
        passphraseBytes: ByteArray,
        salt: ByteArray,
        mCostKib: Int,
        tCost: Int,
        pCost: Int,
    ): ByteArray {
        val stretched = Pbkdf2Sha256.deriveArgon2id(passphraseBytes, salt, mCostKib, tCost, pCost)
        val input = KeyBytes.concat(VaultKeyConfig.LABEL_DEVICE_BIND.toByteArray(Charsets.UTF_8), stretched)
        try {
            return deviceSecret.mac(input)
        } finally {
            stretched.fill(0)
            input.fill(0)
        }
    }

    /** PBKDF2-HMAC-SHA256 in Rust (v1 headers), then bound to this phone via Keystore HMAC. */
    private fun derivePbkdf2PassphraseKey(passphraseBytes: ByteArray, salt: ByteArray, iterations: Int): ByteArray {
        val stretched = Pbkdf2Sha256.derive(passphraseBytes, salt, iterations)
        val input = KeyBytes.concat(VaultKeyConfig.LABEL_DEVICE_BIND.toByteArray(Charsets.UTF_8), stretched)
        try {
            return deviceSecret.mac(input)
        } finally {
            stretched.fill(0)
            input.fill(0)
        }
    }

    private fun randomBytes(n: Int): ByteArray {
        val injected = random
        if (injected != null) return ByteArray(n).also { injected.nextBytes(it) }
        NativeVaultCore.requireLoaded()
        return NativeVaultCore.nativeRandomBytes(n)
    }

    private fun restoreNeeded() = UnlockResult.Failure("Restore needed: this phone no longer holds the key for this vault")

    private fun interrupted() = UnlockResult.Failure("The vault was locked while unlocking")
}
