package com.example.telegramstorage.api

import java.io.IOException

/**
 * Stores the Telegram `api_id` / `api_hash` encrypted with [cipher], so they are never kept in
 * plain text. Older builds kept them in plain text; [load] migrates them from [legacy] on first
 * read and removes the plain-text copy. Pure logic: [CredentialStore] wires it to Android.
 */
class CredentialVault(
    private val cipher: SecretCipher,
    private val storage: BlobStorage,
    private val legacy: LegacyCredentialSource,
    private val log: (message: String, error: Throwable?) -> Unit = { _, _ -> },
) {
    /**
     * Saved credentials, or null if none are stored or they were permanently lost / corrupt.
     *
     * Transient Keystore errors are propagated without deleting the saved blob or wrapping key.
     */
    @Synchronized
    fun load(): ApiCredentials.Credentials? {
        migrateLegacy()
        val blob = storage.read() ?: return null
        val text = try {
            String(cipher.decrypt(blob), Charsets.UTF_8)
        } catch (e: Exception) {
            if (isPermanentKeyFailure(e)) {
                // Keystore wiped or blob corrupt: clear and ask the user to enter them again.
                log("Saved API credentials are unreadable; asking again", e)
                clear()
                return null
            }
            // Transient Keystore failure: keep the encrypted blob intact so next attempt succeeds.
            log("Transient error reading saved API credentials", e)
            throw e
        }

        val sep = text.indexOf(':')
        if (sep <= 0) {
            log("Saved API credentials payload is malformed; asking again", null)
            clear()
            return null
        }
        val id = text.substring(0, sep).toIntOrNull()
        val hash = text.substring(sep + 1)
        return if (id != null && id > 0 && hash.isNotBlank()) {
            ApiCredentials.Credentials(id, hash)
        } else {
            null
        }
    }

    /** Persist [apiId] / [apiHash]. Throws if they could not be written. */
    @Synchronized
    fun save(apiId: Int, apiHash: String) {
        val blob = cipher.encrypt("$apiId:${apiHash.trim()}".toByteArray(Charsets.UTF_8))
        if (!storage.write(blob)) throw IOException("Could not save API credentials")
    }

    @Synchronized
    fun clear() {
        storage.clear()
        legacy.clear()
        cipher.deleteKey()
    }

    private fun migrateLegacy() {
        val id = legacy.apiId
        val hash = legacy.apiHash
        if (id == 0 && hash == null) return
        try {
            if (id != 0 && !hash.isNullOrBlank() && storage.read() == null) save(id, hash)
            legacy.clear()
        } catch (e: Exception) {
            log("Could not migrate API credentials", e)
        }
    }
}
