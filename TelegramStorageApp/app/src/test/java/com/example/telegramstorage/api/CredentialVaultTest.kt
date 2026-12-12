package com.example.telegramstorage.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.security.KeyStoreException

class FakeLegacySource(override var apiId: Int = 0, override var apiHash: String? = null) : LegacyCredentialSource {
    var cleared = 0
    override fun clear() {
        apiId = 0
        apiHash = null
        cleared++
    }
}

class CredentialVaultTest {
    private val cipher = FakeCipher()
    private val storage = InMemoryBlobStorage()
    private val legacy = FakeLegacySource()
    private val logged = ArrayList<String>()
    private val vault = CredentialVault(cipher, storage, legacy) { message, _ -> logged += message }

    @Test
    fun nothingStoredMeansNull() {
        assertNull(vault.load())
    }

    @Test
    fun savedCredentialsComeBack() {
        vault.save(123456, "abcdef0123456789")
        assertEquals(ApiCredentials.Credentials(123456, "abcdef0123456789"), vault.load())
    }

    @Test
    fun theHashIsTrimmedOnSave() {
        vault.save(1, "  deadbeef \n")
        assertEquals("deadbeef", vault.load()!!.apiHash)
    }

    @Test
    fun aHashContainingColonsIsKeptWhole() {
        // Only the FIRST colon separates id and hash.
        vault.save(7, "ab:cd")
        assertEquals(ApiCredentials.Credentials(7, "ab:cd"), vault.load())
    }

    @Test
    fun theStoredBlobDoesNotContainThePlainHash() {
        vault.save(123456, "abcdef0123456789")
        assertFalse(storage.blob!!.contains("abcdef"))
    }

    @Test
    fun aFailedWriteThrows() {
        storage.failWrites = true
        assertThrows(IOException::class.java) { vault.save(1, "x") }
    }

    @Test
    fun anUnreadableBlobMeansAskAgain_andEverythingIsWiped() {
        vault.save(1, "hash")
        cipher.keyAvailable = false

        assertNull(vault.load())

        assertNull(storage.blob)
        assertTrue(cipher.keyDeleted)
        assertEquals(1, logged.size)
    }

    @Test
    fun aTransientKeystoreErrorDoesNotWipeSavedCredentials() {
        vault.save(123456, "abcdef0123456789")
        cipher.transientError = KeyStoreException("Keystore temporarily busy")

        assertThrows(KeyStoreException::class.java) { vault.load() }

        assertNotNull("blob stays intact after transient Keystore failure", storage.blob)
        assertFalse("wrapping key is not deleted on transient failure", cipher.keyDeleted)

        cipher.transientError = null
        assertEquals(ApiCredentials.Credentials(123456, "abcdef0123456789"), vault.load())
    }

    @Test
    fun aBlobWithoutASeparatorIsTreatedAsCorrupt() {
        storage.blob = cipher.encrypt("no-separator-here".toByteArray())
        assertNull(vault.load())
        assertNull(storage.blob)
    }

    @Test
    fun aZeroIdOrBlankHashIsNotACredential() {
        storage.blob = cipher.encrypt("0:abc".toByteArray())
        assertNull(vault.load())
        storage.blob = cipher.encrypt("5:   ".toByteArray())
        assertNull(vault.load())
    }

    // ---- migration from the old plain-text preferences ----

    @Test
    fun legacyPlainTextCredentialsAreMigratedAndTheCopyRemoved() {
        legacy.apiId = 42
        legacy.apiHash = "legacyhash"

        assertEquals(ApiCredentials.Credentials(42, "legacyhash"), vault.load())

        assertNull(legacy.apiHash)
        assertFalse(storage.blob!!.contains("legacyhash"))
    }

    @Test
    fun legacyCredentialsNeverOverwriteNewerSecureOnes() {
        vault.save(1, "new")
        legacy.apiId = 42
        legacy.apiHash = "old"

        assertEquals(ApiCredentials.Credentials(1, "new"), vault.load())
        assertNull(legacy.apiHash) // still removed
    }

    @Test
    fun incompleteLegacyCredentialsAreDroppedNotMigrated() {
        legacy.apiId = 42
        legacy.apiHash = "   "

        assertNull(vault.load())
        assertNull(storage.blob)
        assertEquals(0, legacy.apiId)
    }

    @Test
    fun aFailedMigrationKeepsTheLegacyCopySoNothingIsLost() {
        legacy.apiId = 42
        legacy.apiHash = "legacyhash"
        storage.failWrites = true

        assertNull(vault.load())

        assertEquals("legacyhash", legacy.apiHash)
        assertEquals(listOf("Could not migrate API credentials"), logged)
    }

    // ---- clear ----

    @Test
    fun clearWipesEverythingAndDeletesTheWrappingKey() {
        vault.save(1, "hash")
        legacy.apiId = 9
        legacy.apiHash = "x"

        vault.clear()

        assertNull(storage.blob)
        assertEquals(0, legacy.apiId)
        assertTrue(cipher.keyDeleted)
    }
}
