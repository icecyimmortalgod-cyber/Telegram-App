package com.example.telegramstorage.vault.panic

import com.example.telegramstorage.vault.PanicListener
import com.example.telegramstorage.vault.VaultPanic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class VaultPanicTriggerTest {
    private class Recording : VaultPanic {
        val calls = mutableListOf<Boolean>()
        override fun register(listener: PanicListener) = Unit
        override fun unregister(listener: PanicListener) = Unit
        override suspend fun trigger(hard: Boolean) { calls += hard }
    }

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @Test fun fireIsSoftByDefault() = runBlocking {
        val panic = Recording()
        VaultPanicTrigger(panic, scope()).fire().join()
        assertEquals(listOf(false), panic.calls)
    }

    @Test fun fireForwardsHard() = runBlocking {
        val panic = Recording()
        VaultPanicTrigger(panic, scope()).fire(hard = true).join()
        assertEquals(listOf(true), panic.calls)
    }
}
