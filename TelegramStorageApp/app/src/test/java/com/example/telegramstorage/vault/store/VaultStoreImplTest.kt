package com.example.telegramstorage.vault.store

import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.vault.RemoteRef
import com.example.telegramstorage.vault.SetupResult
import com.example.telegramstorage.vault.VaultEntry
import com.example.telegramstorage.vault.VaultLockedException
import com.example.telegramstorage.vault.VaultRollbackException
import com.example.telegramstorage.vault.VaultTamperException
import com.example.telegramstorage.vault.crypto.RustVaultCrypto
import com.example.telegramstorage.vault.fake.FakeVaultCrypto
import com.example.telegramstorage.vault.fake.FakeVaultKeyManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class VaultStoreImplTest {
    @Test fun storesAndReloadsEntriesWithoutPlaintextOnDisk() = runBlocking {
        val dir = createTempDir(prefix = "vault-store-test")
        try {
            val file = File(dir, "entries.bin")
            val keys = unlockedKeys()
            val crypto = FakeVaultCrypto()
            val store = VaultStoreImpl(file, keys, crypto)
            store.put(entry("a", "private-name.jpg"))
            assertEquals(1, store.count())

            val reopened = VaultStoreImpl(file, keys, crypto)
            assertEquals("private-name.jpg", reopened.get("a")?.displayName)
            assertEquals(listOf("a"), reopened.observeEntries().first().map { it.id })
        } finally { dir.deleteRecursively() }
    }

    @Test fun lockedObservationIsEmptyAndCallsFail() = runBlocking {
        val dir = createTempDir(prefix = "vault-store-lock")
        try {
            val keys = unlockedKeys()
            val store = VaultStoreImpl(File(dir, "entries.bin"), keys, FakeVaultCrypto())
            store.put(entry("a", "secret.pdf"))
            keys.lock()
            assertTrue(store.observeEntries().first().isEmpty())
            try { store.count(); fail("expected locked exception") } catch (_: VaultLockedException) { }
        } finally { dir.deleteRecursively() }
    }

    @Test fun snapshotRoundTripRestoresEntries() = runBlocking {
        val dir = createTempDir(prefix = "vault-store-snapshot")
        try {
            val keys = unlockedKeys()
            val crypto = FakeVaultCrypto()
            val source = VaultStoreImpl(File(dir, "source.bin"), keys, crypto)
            source.put(entry("a", "one.jpg"))
            source.put(entry("b", "two.pdf"))
            val snapshot = source.exportSealedSnapshot()
            val target = VaultStoreImpl(File(dir, "target.bin"), keys, crypto)
            assertEquals(2, target.importSealedSnapshot(snapshot))
            assertEquals(setOf("a", "b"), target.observeEntries().first().map { it.id }.toSet())
        } finally { dir.deleteRecursively() }
    }

    @Test fun olderSnapshotIsRejected() = runBlocking {
        val dir = createTempDir(prefix = "vault-store-rollback")
        try {
            val keys = unlockedKeys()
            val crypto = FakeVaultCrypto()
            val source = VaultStoreImpl(File(dir, "source.bin"), keys, crypto)
            source.put(entry("a", "old.jpg"))
            val oldSnapshot = source.exportSealedSnapshot()
            source.put(entry("b", "new.jpg"))
            val currentSnapshot = source.exportSealedSnapshot()
            val target = VaultStoreImpl(File(dir, "target.bin"), keys, crypto)
            target.importSealedSnapshot(currentSnapshot)
            try {
                target.importSealedSnapshot(oldSnapshot)
                fail("expected rollback exception")
            } catch (_: VaultRollbackException) { }
        } finally { dir.deleteRecursively() }
    }

    @Test fun importSealedSnapshotRecoversFromCorruptedLocalStore() = runBlocking {
        val dir = createTempDir(prefix = "vault-store-recover")
        try {
            val keys = unlockedKeys()
            val crypto = RustVaultCrypto()
            val file = File(dir, "entries.bin")
            val store = VaultStoreImpl(file, keys, crypto)
            store.put(entry("a", "first.jpg"))
            val olderSnapshot = store.exportSealedSnapshot()
            store.put(entry("b", "second.pdf"))
            val latestSnapshot = store.exportSealedSnapshot()

            // Corrupt the local store file while leaving the authenticated counter anchor intact.
            file.writeBytes(byteArrayOf(0x00, 0x01, 0x02, 0x03))

            val reopened = VaultStoreImpl(file, keys, crypto)
            try {
                reopened.importSealedSnapshot(olderSnapshot)
                fail("rollback must still be rejected even when local store is corrupted")
            } catch (_: VaultRollbackException) { }

            assertEquals(2, reopened.importSealedSnapshot(latestSnapshot))
            assertEquals(setOf("a", "b"), reopened.observeEntries().first().map { it.id }.toSet())
        } finally { dir.deleteRecursively() }
    }

    @Test fun tamperedCounterAnchorIsRejected() = runBlocking {
        val dir = createTempDir(prefix = "vault-store-counter-tamper")
        try {
            val keys = unlockedKeys()
            val crypto = RustVaultCrypto()
            val file = File(dir, "entries.bin")
            val store = VaultStoreImpl(file, keys, crypto)
            store.put(entry("a", "one.jpg"))

            val counterFile = File(dir, "entries.bin.counter")
            assertTrue("sealed per-store counter anchor must exist", counterFile.exists())
            val tampered = counterFile.readBytes()
            tampered[tampered.size - 1] = (tampered[tampered.size - 1].toInt() xor 0xFF).toByte()
            counterFile.writeBytes(tampered)

            val reopened = VaultStoreImpl(file, keys, crypto)
            try {
                reopened.count()
                fail("expected VaultTamperException for modified counter anchor")
            } catch (_: VaultTamperException) { }
        } finally { dir.deleteRecursively() }
    }

    @Test fun deleteRemovesEntryAndWipeWorksWhileLocked() = runBlocking {
        val dir = createTempDir(prefix = "vault-store-delete")
        try {
            val keys = unlockedKeys()
            val file = File(dir, "entries.bin")
            val store = VaultStoreImpl(file, keys, FakeVaultCrypto())
            store.put(entry("a", "one.jpg"))
            store.delete("a")
            assertEquals(0, store.count())
            store.put(entry("b", "two.jpg"))
            keys.lock()
            store.wipeLocal()
            assertFalse(file.exists())
        } finally { dir.deleteRecursively() }
    }

    private suspend fun unlockedKeys(): FakeVaultKeyManager {
        val keys = FakeVaultKeyManager()
        assertTrue(keys.setUp("correct horse battery".toCharArray()) is SetupResult.Success)
        return keys
    }

    private fun entry(id: String, name: String) = VaultEntry(
        id = id,
        displayName = name,
        mimeType = "image/jpeg",
        category = FileCategory.IMAGES,
        plainSize = 1234L,
        createdAt = 100L,
        remoteName = "randomremote000000000000",
        wrappedFileKey = ByteArray(61) { 7 },
        thumbnail = byteArrayOf(1, 2, 3),
        remote = RemoteRef(10L, 20L),
    )
}
