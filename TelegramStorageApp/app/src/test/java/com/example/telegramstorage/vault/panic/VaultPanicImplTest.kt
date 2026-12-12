package com.example.telegramstorage.vault.panic

import com.example.telegramstorage.vault.PanicListener
import com.example.telegramstorage.vault.VaultKeyManager
import com.example.telegramstorage.vault.VaultLockState
import com.example.telegramstorage.vault.VaultStore
import com.example.telegramstorage.vault.VaultTempFiles
import com.example.telegramstorage.vault.fake.FakeVaultKeyManager
import com.example.telegramstorage.vault.fake.FakeVaultStore
import com.example.telegramstorage.vault.fake.FakeVaultTempFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Collections

class VaultPanicImplTest {
    private val events: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private class RecordingKeyManager(
        private val inner: VaultKeyManager,
        private val events: MutableList<String>,
        private val failWith: Throwable? = null,
    ) : VaultKeyManager by inner {
        var lastHard: Boolean? = null
        var lockCalled = false
        override fun lock() {
            lockCalled = true
            inner.lock()
        }
        override suspend fun panic(hard: Boolean) {
            events += "keys"
            lastHard = hard
            failWith?.let { throw it }
            inner.panic(hard)
        }
    }

    private class RecordingTempFiles(
        private val events: MutableList<String>,
        private val failWith: Throwable? = null,
    ) : VaultTempFiles {
        override fun newTempFile(prefix: String): File = throw UnsupportedOperationException()
        override fun wipeAll() {
            events += "temp"
            failWith?.let { throw it }
        }
    }

    private class RecordingStore(
        private val inner: VaultStore,
        private val events: MutableList<String>,
        private val failWith: Throwable? = null,
    ) : VaultStore by inner {
        override suspend fun clearMemory() {
            events += "store-mem"
            failWith?.let { throw it }
            inner.clearMemory()
        }
        override suspend fun wipeLocal() {
            events += "store"
            failWith?.let { throw it }
            inner.wipeLocal()
        }
    }

    private fun listener(name: String, fail: Throwable? = null) = object : PanicListener {
        override suspend fun onPanic(hard: Boolean) {
            events += name
            fail?.let { throw it }
        }
    }

    private fun build(
        keyFail: Throwable? = null,
        tempFail: Throwable? = null,
        storeFail: Throwable? = null,
    ): Triple<VaultPanicImpl, RecordingKeyManager, FakeVaultKeyManager> {
        val fakeKm = FakeVaultKeyManager(startSetUp = true)
        val km = RecordingKeyManager(fakeKm, events, keyFail)
        val store = RecordingStore(FakeVaultStore(fakeKm), events, storeFail)
        val panic = VaultPanicImpl(km, store, RecordingTempFiles(events, tempFail))
        return Triple(panic, km, fakeKm)
    }

    @Test fun softPanicClearsMemoryWithoutWipingLocalStore() = runBlocking {
        val (panic, _, _) = build()
        panic.register(listener("L1"))
        panic.register(listener("L2"))
        panic.trigger(hard = false)
        assertEquals(listOf("keys", "temp", "store-mem", "L1", "L2"), events.toList())
    }

    @Test fun hardPanicWipesLocalStore() = runBlocking {
        val (panic, _, _) = build()
        panic.register(listener("L1"))
        panic.trigger(hard = true)
        assertEquals(listOf("keys", "temp", "store", "L1"), events.toList())
    }

    @Test fun softAndHardAreForwardedToTheKeyManager() = runBlocking {
        val (panic, km, _) = build()
        panic.trigger(hard = true)
        assertEquals(true, km.lastHard)
        panic.trigger(hard = false)
        assertEquals(false, km.lastHard)
    }

    @Test fun realPanicPutsTheKeyManagerIntoPanicked() = runBlocking {
        val (panic, _, fakeKm) = build()
        panic.trigger()
        assertEquals(VaultLockState.PANICKED, fakeKm.state.value)
        assertFalse(fakeKm.biometricAvailable())
    }

    @Test fun failingKeyManagerPanicFallsBackToLock() = runBlocking {
        val (panic, km, fakeKm) = build(keyFail = IllegalStateException("k"))
        panic.trigger(hard = false)
        assertTrue(km.lockCalled)
        assertEquals(VaultLockState.LOCKED, fakeKm.state.value)
    }

    @Test fun everyStepFailingStillRunsEverythingAndNeverThrows() = runBlocking {
        val (panic, _, _) = build(
            keyFail = IllegalStateException("k"),
            tempFail = java.io.IOException("t"),
            storeFail = RuntimeException("s"),
        )
        panic.register(listener("L1", fail = Error("boom")))
        panic.register(listener("L2", fail = CancellationException("cancelled itself")))
        panic.register(listener("L3"))
        val report = panic.runPanic(hard = true)
        assertEquals(listOf("keys", "temp", "store", "L1", "L2", "L3"), events.toList())
        assertEquals(5, report.failedSteps)
        assertEquals(6, report.totalSteps)
    }

    @Test fun oneFailureDoesNotStopTheLaterSteps() = runBlocking {
        val (panic, _, _) = build(keyFail = IllegalStateException("k"))
        panic.register(listener("L1"))
        panic.trigger()
        assertEquals(listOf("keys", "temp", "store-mem", "L1"), events.toList())
    }

    @Test fun aHangingStepIsSkippedAfterTheTimeout() = runBlocking {
        val (panic, _, _) = build()
        panic.stepTimeoutMs = 100
        panic.register(object : PanicListener {
            override suspend fun onPanic(hard: Boolean) {
                events += "hang"
                delay(60_000)
            }
        })
        panic.register(listener("after"))
        val started = System.currentTimeMillis()
        val report = panic.runPanic(false)
        assertTrue(System.currentTimeMillis() - started < 5_000)
        assertEquals(listOf("keys", "temp", "store-mem", "hang", "after"), events.toList())
        assertEquals(1, report.failedSteps)
    }

    @Test fun cancellingTheCallerDoesNotStopThePanic() = runBlocking {
        val (panic, _, _) = build()
        val inFirst = CompletableDeferred<Unit>()
        panic.register(object : PanicListener {
            override suspend fun onPanic(hard: Boolean) {
                events += "slow"
                inFirst.complete(Unit)
                delay(200)
            }
        })
        panic.register(listener("last"))
        val job = launch(Dispatchers.Default) { panic.trigger() }
        inFirst.await()
        job.cancel()
        job.join()
        assertEquals(listOf("keys", "temp", "store-mem", "slow", "last"), events.toList())
    }

    @Test fun unregisteredListenerIsNotCalledAndRegisterIsIdempotent() = runBlocking {
        val (panic, _, _) = build()
        val a = listener("A")
        val b = listener("B")
        panic.register(a)
        panic.register(a)
        panic.register(b)
        panic.unregister(b)
        panic.trigger()
        assertEquals(listOf("keys", "temp", "store-mem", "A"), events.toList())
    }

    @Test fun aListenerMayUnregisterItselfWhileRunning() = runBlocking {
        val (panic, _, _) = build()
        lateinit var self: PanicListener
        self = object : PanicListener {
            override suspend fun onPanic(hard: Boolean) {
                events += "self"
                panic.unregister(self)
            }
        }
        panic.register(self)
        panic.register(listener("next"))
        panic.trigger()
        assertEquals(listOf("keys", "temp", "store-mem", "self", "next"), events.toList())
    }

    @Test fun twoTriggersRunOneAfterTheOther() = runBlocking {
        val (panic, _, _) = build()
        panic.register(listener("L"))
        val a = launch(Dispatchers.Default) { panic.trigger() }
        val b = launch(Dispatchers.Default) { panic.trigger() }
        a.join(); b.join()
        val e = events.toList()
        val one = listOf("keys", "temp", "store-mem", "L")
        assertEquals(one + one, e)
    }

    @Test fun worksWithTheFakeTempFilesToo() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("vpt").toFile()
        val temp = FakeVaultTempFiles(dir)
        temp.newTempFile("abc")
        val fakeKm = FakeVaultKeyManager(startSetUp = true)
        VaultPanicImpl(fakeKm, FakeVaultStore(fakeKm), temp).trigger()
        assertEquals(0, dir.listFiles()!!.size)
        dir.deleteRecursively()
        Unit
    }
}
