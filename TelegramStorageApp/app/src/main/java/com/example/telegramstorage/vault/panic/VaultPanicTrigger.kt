package com.example.telegramstorage.vault.panic

import com.example.telegramstorage.vault.VaultPanic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fire-and-forget entry point for the three triggers (button, shake, tile). Runs the panic on an
 * app-wide scope so it survives the screen or service that asked for it.
 *
 * [fire] is SOFT by default (locks, destroys the biometric key, wipes temp files and the local
 * list). A hard panic also removes the device secret, and until the Release 3 restore exists the
 * vault cannot be opened again, so only ask for it deliberately.
 */
@Singleton
class VaultPanicTrigger internal constructor(
    private val panic: VaultPanic,
    private val scope: CoroutineScope,
) {
    @Inject
    constructor(panic: VaultPanic) : this(panic, CoroutineScope(SupervisorJob() + Dispatchers.IO))

    fun fire(hard: Boolean = false): Job = scope.launch { panic.trigger(hard) }
}
