package com.example.telegramstorage.api

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.security.KeyStoreException

/** Fake "Keystore": scrambles bytes with a constant XOR so the blob never equals the plain text. */
class FakeCipher : SecretCipher {
    var keyDeleted = false
    var keyAvailable = true
    var transientError: Exception? = null

    override fun encrypt(plain: ByteArray): String {
        transientError?.let { throw it }
        keyDeleted = false
        return "fake:" + plain.joinToString(",") { (it.toInt() xor 0x5A).toString() }
    }

    override fun decrypt(blob: String): ByteArray {
        transientError?.let { throw it }
        if (!keyAvailable) throw KeyPermanentFailureException("Keystore key is gone")
        if (!blob.startsWith("fake:")) throw KeyPermanentFailureException("Unknown key format")
        val body = blob.removePrefix("fake:")
        if (body.isEmpty()) return ByteArray(0)
        return body.split(',').map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
    }

    override fun deleteKey() {
        keyDeleted = true
    }
}

class InMemoryBlobStorage(var blob: String? = null) : BlobStorage {
    var failWrites = false
    override fun read(): String? = blob
    override fun write(blob: String): Boolean {
        if (failWrites) return false
        this.blob = blob
        return true
    }
    override fun clear() {
        blob = null
    }
}

class KeyVaultTest {
    private val cipher = FakeCipher()
    private val storage = InMemoryBlobStorage()
    private val pendingStorage = InMemoryBlobStorage()
    private val vault = KeyVault(cipher, storage, pendingStorage)

    // Deliberately not a palindrome and not constant, so "reversed" or "unchanged" bugs show up.
    private val key = ByteArray(32) { (it * 7 + 3).toByte() }
    private val pendingKey = ByteArray(32) { (it * 13 + 5).toByte() }

    @Test
    fun loadIsNullBeforeAnythingWasSaved() {
        assertNull(vault.load())
    }

    @Test
    fun savedKeyComesBackUnchanged() {
        vault.save(key)
        assertArrayEquals(key, vault.load())
    }

    @Test
    fun onlyCiphertextIsStored() {
        vault.save(key)
        val stored = storage.blob!!
        assertNotEquals(key.joinToString(","), stored.removePrefix("fake:"))
        assertTrue(stored.startsWith("fake:"))
    }

    @Test
    fun generateGivesAFreshThirtyTwoByteKeyEachTime() {
        val a = vault.generate()
        val b = vault.generate()
        assertEquals(32, a.size)
        assertFalse(a.contentEquals(b))
    }

    @Test
    fun generateDoesNotStoreAnything() {
        vault.generate()
        assertNull(storage.blob)
    }

    @Test
    fun anUnreadableKeyIsReportedAsLostNotAsMissing() {
        vault.save(key)
        cipher.keyAvailable = false // Keystore wiped / app data restored on another device
        val e = assertThrows(KeyLostException::class.java) { vault.load() }
        assertTrue(e.message!!.contains("can no longer be read"))
        assertTrue(e.cause is KeyPermanentFailureException)
    }

    @Test
    fun aCorruptBlobIsReportedAsLost() {
        storage.blob = "garbage"
        assertThrows(KeyLostException::class.java) { vault.load() }
    }

    @Test
    fun aTransientKeystoreErrorIsNotMisclassifiedAsPermanentKeyLoss() {
        vault.save(key)
        cipher.transientError = KeyStoreException("keystore daemon temporarily unavailable")

        assertThrows(KeyStoreException::class.java) { vault.load() }

        cipher.transientError = null
        assertArrayEquals("blob was not damaged and reads back once Keystore recovers", key, vault.load())
    }

    @Test
    fun pendingKeyIsStoredAndClearedIndependentlyOfPrimaryKey() {
        vault.save(key)
        vault.savePending(pendingKey)

        assertArrayEquals(key, vault.load())
        assertArrayEquals(pendingKey, vault.loadPending())

        vault.clearPending()
        assertNull(vault.loadPending())
        assertArrayEquals("primary key remains intact", key, vault.load())
        assertFalse("clearing pending does not delete the wrapping key", cipher.keyDeleted)
    }

    @Test
    fun aFailedWriteThrowsSoCallersNeverAssumeTheKeyWasSaved() {
        storage.failWrites = true
        assertThrows(IOException::class.java) { vault.save(key) }
        assertNull(vault.load())
    }

    @Test
    fun clearForgetsPrimaryAndPendingKeysAndDeletesTheWrappingKey() {
        vault.save(key)
        vault.savePending(pendingKey)
        vault.clear()
        assertNull(vault.load())
        assertNull(vault.loadPending())
        assertTrue(cipher.keyDeleted)
    }
}
