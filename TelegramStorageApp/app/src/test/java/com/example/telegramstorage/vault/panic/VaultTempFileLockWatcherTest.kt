package com.example.telegramstorage.vault.panic

import com.example.telegramstorage.vault.VaultTempFiles
import com.example.telegramstorage.vault.fake.FakeVaultKeyManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.io.File

class VaultTempFileLockWatcherTest {
    private class Counting : VaultTempFiles {
        var wipes = 0
        override fun newTempFile(prefix: String): File = throw UnsupportedOperationException()
        override fun wipeAll() { wipes++ }
    }

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @Test fun wipesWhenTheVaultIsNotUnlockedAndAfterEveryLock() = runBlocking {
        val km = FakeVaultKeyManager(startSetUp = true)
        val temp = Counting()
        val job = VaultTempFileLockWatcher(km, temp, scope()).start()

        assertEquals(1, temp.wipes) // starts LOCKED: wiped once at start
        km.unlockWithPassphrase(FakeVaultKeyManager.DEMO_PASSPHRASE.toCharArray())
        assertEquals(1, temp.wipes) // UNLOCKED: nothing to wipe
        km.lock()
        assertEquals(2, temp.wipes)
        km.unlockWithPassphrase(FakeVaultKeyManager.DEMO_PASSPHRASE.toCharArray())
        km.panic(false)
        assertEquals(3, temp.wipes)
        job.cancelAndJoin()
    }

    @Test fun startTwiceReturnsTheSameJob() = runBlocking {
        val km = FakeVaultKeyManager(startSetUp = true)
        val watcher = VaultTempFileLockWatcher(km, Counting(), scope())
        val a = watcher.start()
        val b = watcher.start()
        assertSame(a, b)
        a.cancelAndJoin()
    }
}
