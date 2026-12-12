package com.example.telegramstorage.vault.panic

import com.example.telegramstorage.vault.VaultKeyManager
import com.example.telegramstorage.vault.VaultLockState
import com.example.telegramstorage.vault.VaultTempFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * OPTIONAL helper. The contract says temp files are wiped "on lock", but no track owns that call.
 * Call [start] once (for example from Application.onCreate) and every time the vault leaves
 * UNLOCKED the temp files are wiped. Calling [start] again does nothing.
 */
@Singleton
class VaultTempFileLockWatcher internal constructor(
    private val keyManager: VaultKeyManager,
    private val tempFiles: VaultTempFiles,
    private val scope: CoroutineScope,
) {
    @Inject
    constructor(keyManager: VaultKeyManager, tempFiles: VaultTempFiles) :
        this(keyManager, tempFiles, CoroutineScope(SupervisorJob() + Dispatchers.IO))

    private var job: Job? = null

    @Synchronized
    fun start(): Job {
        job?.let { return it }
        val started = scope.launch {
            keyManager.state.collect { state ->
                if (state != VaultLockState.UNLOCKED) {
                    try {
                        tempFiles.wipeAll()
                    } catch (_: Exception) {
                        // Keep watching.
                    }
                }
            }
        }
        job = started
        return started
    }
}
