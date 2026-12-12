package com.example.telegramstorage.api

import android.content.Context

/**
 * Holds the random 256-bit key that encrypts the Room metadata database (SQLCipher).
 *
 * Same scheme as [DatabaseKeyStore] (key wrapped by an AES-GCM key in the Android Keystore, only
 * the ciphertext is stored) but with its own Keystore alias and its own preferences file, so
 * resetting TDLib's key never touches this one and vice versa.
 */
class RoomDatabaseKeyStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val vault = KeyVault(
        cipher = KeystoreCrypto(ALIAS),
        storage = PrefsBlobStorage({ prefs }, PREF_BLOB),
    )

    /** True if a wrapped key is stored (it may still be unreadable, see [load]). */
    fun hasKey(): Boolean = prefs.getString(PREF_BLOB, null) != null

    /** The stored key, or null if none exists. Throws [KeyLostException] if it can't be decrypted. */
    fun load(): ByteArray? = vault.load()

    fun generate(): ByteArray = vault.generate()

    fun save(key: ByteArray) = vault.save(key)

    fun clear() = vault.clear()

    private companion object {
        const val PREFS = "room_db_key"
        const val PREF_BLOB = "blob"
        const val ALIAS = "room_db_key_wrapper"
    }
}
