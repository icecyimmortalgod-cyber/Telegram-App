package com.example.telegramstorage.api

import java.io.IOException
import java.security.SecureRandom

/**
 * The stored database key can no longer be read back (Keystore wiped, app data restored onto
 * another device, ...). The database can't be opened any more; the only recovery is
 * `AuthService.resetLocalData()`.
 */
class KeyLostException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Holds the random key that encrypts TDLib's on-disk database: encrypted with [cipher], only the
 * ciphertext goes into [storage]. Pure logic, no Android types, so it is unit-tested directly;
 * [DatabaseKeyStore] wires it to the Android Keystore and SharedPreferences.
 *
 * An optional [pendingStorage] slot supports crash-safe key migration (write pending -> apply key
 * in TDLib -> promote to primary -> clear pending) so a crash or write failure never leaves the
 * database encrypted with an unsaved key.
 */
class KeyVault(
    private val cipher: SecretCipher,
    private val storage: BlobStorage,
    private val pendingStorage: BlobStorage? = null,
    private val random: SecureRandom? = null,
) {
    /** A fresh 32-byte key generated inside Rust (`OsRng`). Not stored until [save] or [savePending] is called. */
    fun generate(): ByteArray {
        val injected = random
        if (injected != null) return ByteArray(KEY_BYTES).also { injected.nextBytes(it) }
        com.example.telegramstorage.vault.nativecore.NativeVaultCore.requireLoaded()
        return com.example.telegramstorage.vault.nativecore.NativeVaultCore.nativeRandomBytes(KEY_BYTES)
    }

    /**
     * Saved key, or null if none was ever stored.
     *
     * Throws [KeyLostException] only on permanent key loss or blob corruption. Transient Keystore
     * errors are propagated directly so callers do not trigger a destructive reset.
     */
    @Synchronized
    fun load(): ByteArray? = readFrom(storage)

    /** Persist [key]. Throws if it could not be written, so callers never assume a key was saved. */
    @Synchronized
    fun save(key: ByteArray) {
        if (!storage.write(cipher.encrypt(key))) throw IOException("Could not save database key")
    }

    /** Stage a replacement key before asking TDLib to re-encrypt an existing database. */
    @Synchronized
    fun savePending(key: ByteArray) {
        val target = pendingStorage ?: return
        if (!target.write(cipher.encrypt(key))) throw IOException("Could not stage pending database key")
    }

    /** Load a staged key left behind by an interrupted encryption upgrade, if any. */
    @Synchronized
    fun loadPending(): ByteArray? = pendingStorage?.let { readFrom(it) }

    /** Remove any staged key without touching the primary key or the Keystore wrapping key. */
    @Synchronized
    fun clearPending() {
        pendingStorage?.clear()
    }

    /** Forget the primary and pending keys and delete the wrapping key. */
    @Synchronized
    fun clear() {
        storage.clear()
        pendingStorage?.clear()
        cipher.deleteKey()
    }

    private fun readFrom(source: BlobStorage): ByteArray? {
        val blob = source.read() ?: return null
        return try {
            cipher.decrypt(blob)
        } catch (e: Exception) {
            if (isPermanentKeyFailure(e)) {
                throw KeyLostException(
                    "The saved database encryption key can no longer be read (${e.javaClass.simpleName}).",
                    e,
                )
            }
            throw e
        }
    }

    companion object {
        const val KEY_BYTES = 32
    }
}
