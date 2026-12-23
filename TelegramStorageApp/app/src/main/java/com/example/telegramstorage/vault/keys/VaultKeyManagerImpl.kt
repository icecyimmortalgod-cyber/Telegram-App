package com.example.telegramstorage.vault.keys

import android.content.Context
import android.os.SystemClock
import androidx.fragment.app.FragmentActivity
import com.example.telegramstorage.vault.SetupResult
import com.example.telegramstorage.vault.UnlockResult
import com.example.telegramstorage.vault.VaultKey
import com.example.telegramstorage.vault.VaultKeyManager
import com.example.telegramstorage.vault.VaultLockState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The real [VaultKeyManager] (Track B). Thin Android glue: builds the Keystore device secret,
 * biometric gateway, header file, and monotonic brute-force throttle around [VaultKeyCore].
 */
@Singleton
class VaultKeyManagerImpl @Inject constructor(
    @ApplicationContext context: Context,
    private val alertSink: UnlockAlertSink,
) : VaultKeyManager {

    private val appContext = context.applicationContext
    private val gateway = AndroidBiometricGateway(appContext)
    private val attemptMutex = Mutex()
    private val throttleMutex = Mutex()
    private val throttlePrefs = appContext.getSharedPreferences("vault_unlock_attempts_v2", Context.MODE_PRIVATE)

    // In-process monotonic deadline immune to wall-clock rollback; persisted count survives restarts.
    @Volatile private var blockedUntilElapsedMs: Long = 0L

    // noBackupFilesDir: the header only works with this phone's Keystore keys, so it must not be backed up.
    private val core = VaultKeyCore(
        headerStore = FileHeaderStore(File(appContext.noBackupFilesDir, "vault/vault_keys.bin")),
        deviceSecret = KeystoreDeviceSecret(),
        biometric = gateway,
        useArgon2id = true,
    )

    override val state: StateFlow<VaultLockState> get() = core.state

    override fun isSetUp(): Boolean = core.isSetUp()

    override fun biometricAvailable(): Boolean = core.biometricAvailable()

    override suspend fun setUp(passphrase: CharArray): SetupResult = core.setUp(passphrase)

    override suspend fun unlockWithBiometric(activity: FragmentActivity): UnlockResult {
        val result = core.unlockWithBiometric { wrapped -> gateway.unwrap(activity, wrapped) }
        if (result == UnlockResult.Success) clearAttempts()
        return result
    }

    override suspend fun unlockWithPassphrase(passphrase: CharArray): UnlockResult = attemptMutex.withLock {
        val blocked = checkBlocked()
        if (blocked != null) return@withLock blocked
        val result = core.unlockWithPassphrase(passphrase)
        when (result) {
            UnlockResult.WrongPassphrase -> recordFailedAttempt()
            UnlockResult.Success -> clearAttempts()
            else -> Unit
        }
        result
    }

    override suspend fun changePassphrase(currentPassphrase: CharArray, newPassphrase: CharArray): UnlockResult = attemptMutex.withLock {
        val blocked = checkBlocked()
        if (blocked != null) return@withLock blocked
        val result = core.changePassphrase(currentPassphrase, newPassphrase)
        when (result) {
            UnlockResult.WrongPassphrase -> recordFailedAttempt()
            UnlockResult.Success -> clearAttempts()
            else -> Unit
        }
        result
    }

    override fun exportRecoveryHeader(): ByteArray? = core.exportRecoveryHeader()

    override suspend fun restoreFromRecoveryHeader(header: ByteArray, passphrase: CharArray, recoveryCode: CharArray): UnlockResult = attemptMutex.withLock {
        val blocked = checkBlocked()
        if (blocked != null) {
            recoveryCode.fill('\u0000')
            return@withLock blocked
        }
        val result = core.restoreFromRecoveryHeader(header, passphrase, recoveryCode)
        when (result) {
            UnlockResult.Success -> clearAttempts()
            UnlockResult.WrongPassphrase -> recordFailedAttempt()
            else -> Unit
        }
        result
    }

    private suspend fun checkBlocked(): UnlockResult.Throttled? = throttleMutex.withLock {
        val elapsedNow = SystemClock.elapsedRealtime()
        if (blockedUntilElapsedMs > elapsedNow) {
            return@withLock UnlockResult.Throttled(blockedUntilElapsedMs - elapsedNow)
        }
        // After a process restart, enforce the remaining wait from the last failed attempt's backoff.
        // Prefer monotonic elapsedRealtime within the same boot (immune to wall-clock forward/backward jumps);
        // across a reboot, fall back to wall-clock with rollback protection.
        val count = throttlePrefs.getInt(KEY_COUNT, 0)
        if (count > FREE_ATTEMPTS) {
            val maxDelay = delayForCount(count)
            val savedElapsedStart = throttlePrefs.getLong(KEY_ELAPSED_START, -1L)
            val savedElapsedUntil = throttlePrefs.getLong(KEY_ELAPSED_UNTIL, 0L)
            val remaining = if (savedElapsedStart in 0L..elapsedNow && savedElapsedUntil > savedElapsedStart) {
                (savedElapsedUntil - elapsedNow).coerceIn(0L, maxDelay)
            } else {
                val savedWall = throttlePrefs.getLong(KEY_WALL_UNTIL, 0L)
                val wallNow = System.currentTimeMillis()
                (savedWall - wallNow).coerceIn(0L, maxDelay)
            }
            if (remaining > 0L) {
                blockedUntilElapsedMs = elapsedNow + remaining
                return@withLock UnlockResult.Throttled(remaining)
            }
        }
        null
    }

    private suspend fun recordFailedAttempt() {
        val count = throttleMutex.withLock {
            val nextCount = (throttlePrefs.getInt(KEY_COUNT, 0) + 1).coerceAtMost(16)
            val delayMs = delayForCount(nextCount)
            val elapsedNow = SystemClock.elapsedRealtime()
            val wallNow = System.currentTimeMillis()
            val elapsedUntil = if (delayMs > 0L) elapsedNow + delayMs else 0L
            blockedUntilElapsedMs = elapsedUntil
            throttlePrefs.edit()
                .putInt(KEY_COUNT, nextCount)
                .putLong(KEY_WALL_UNTIL, if (delayMs > 0L) wallNow + delayMs else 0L)
                .putLong(KEY_ELAPSED_START, if (delayMs > 0L) elapsedNow else -1L)
                .putLong(KEY_ELAPSED_UNTIL, elapsedUntil)
                .apply()
            nextCount
        }
        if (count >= ALERT_THRESHOLD) {
            val wallNow = System.currentTimeMillis()
            runCatching { withTimeoutOrNull(3_000L) { alertSink.sendVaultSecurityAlert(count, wallNow) } }
        }
    }

    private suspend fun clearAttempts() = throttleMutex.withLock {
        blockedUntilElapsedMs = 0L
        throttlePrefs.edit().clear().apply()
    }

    private fun delayForCount(count: Int): Long {
        if (count <= FREE_ATTEMPTS) return 0L
        val over = (count - FREE_ATTEMPTS - 1).coerceAtMost(6)
        return (BASE_DELAY_MS * (1L shl over)).coerceAtMost(MAX_DELAY_MS)
    }

    override fun freeAttemptsLeft(): Int =
        (FREE_ATTEMPTS - throttlePrefs.getInt(KEY_COUNT, 0)).coerceAtLeast(0)

    override fun currentKey(): VaultKey? = core.currentKey()

    override fun lock() = core.lock()

    override suspend fun panic(hard: Boolean) = core.panic(hard)

    private companion object {
        const val KEY_COUNT = "count"
        const val KEY_WALL_UNTIL = "wall_until"
        const val KEY_ELAPSED_START = "elapsed_start"
        const val KEY_ELAPSED_UNTIL = "elapsed_until"
        const val FREE_ATTEMPTS = 3
        const val ALERT_THRESHOLD = 3
        const val BASE_DELAY_MS = 30_000L
        const val MAX_DELAY_MS = 60L * 60 * 1000
    }
}
