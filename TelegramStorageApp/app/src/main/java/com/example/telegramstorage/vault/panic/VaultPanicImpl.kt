package com.example.telegramstorage.vault.panic

import com.example.telegramstorage.vault.PanicListener
import com.example.telegramstorage.vault.VaultKeyManager
import com.example.telegramstorage.vault.VaultPanic
import com.example.telegramstorage.vault.VaultStore
import com.example.telegramstorage.vault.VaultTempFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Real [VaultPanic]. [trigger] runs, in this order: key manager panic (with synchronous [VaultKeyManager.lock]
 * fallback if panic fails/times out), temp-file wipe, store clear/wipe (memory-only on soft panic so
 * passphrase unlock still recovers the encrypted index; full local wipe on hard panic), then every
 * registered listener. A failing or hanging step is skipped and the rest still run; [trigger] never throws.
 */
@Singleton
class VaultPanicImpl @Inject constructor(
    private val keyManager: VaultKeyManager,
    private val store: VaultStore,
    private val tempFiles: VaultTempFiles,
) : VaultPanic {

    /** What one run did, for tests. Contains no vault data. */
    class Report(val failedSteps: Int, val totalSteps: Int)

    private val listeners = CopyOnWriteArrayList<PanicListener>()
    private val mutex = Mutex()

    /** Overridable in tests. */
    internal var stepTimeoutMs: Long = DEFAULT_STEP_TIMEOUT_MS

    override fun register(listener: PanicListener) {
        listeners.addIfAbsent(listener)
    }

    override fun unregister(listener: PanicListener) {
        listeners.remove(listener)
    }

    override suspend fun trigger(hard: Boolean) {
        runPanic(hard)
    }

    internal suspend fun runPanic(hard: Boolean): Report = withContext(NonCancellable + Dispatchers.IO) {
        mutex.withLock {
            var failed = 0
            var total = 0

            suspend fun step(onFailure: () -> Unit = {}, block: suspend () -> Unit) {
                total++
                try {
                    withTimeout(stepTimeoutMs) { block() }
                } catch (_: Throwable) {
                    // Deliberately swallowed and not logged: nothing may stop the next step.
                    failed++
                    runCatching { onFailure() }
                }
            }

            step(onFailure = { keyManager.lock() }) { keyManager.panic(hard) }
            step { tempFiles.wipeAll() }
            step { if (hard) store.wipeLocal() else store.clearMemory() }
            for (listener in listeners.toList()) {
                step { listener.onPanic(hard) }
            }
            Report(failed, total)
        }
    }

    private companion object {
        const val DEFAULT_STEP_TIMEOUT_MS = 10_000L
    }
}
