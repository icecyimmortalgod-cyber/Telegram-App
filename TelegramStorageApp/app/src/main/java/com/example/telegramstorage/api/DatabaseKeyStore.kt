package com.example.telegramstorage.api

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Holds the random key that encrypts TDLib's on-disk database.
 *
 * The 32-byte key is itself encrypted with an AES-GCM key that lives in the Android Keystore
 * (minSdk 23 guarantees it is available), and only the ciphertext is written to SharedPreferences.
 *
 * If the stored key is permanently unreadable, [load] throws [KeyLostException]. The logic lives
 * in [KeyVault]; this class only connects it to Android.
 */
@Singleton
class DatabaseKeyStore @Inject constructor(
    @ApplicationContext context: Context,
) : DatabaseKeys {
    private val prefsProvider = { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private val vault = KeyVault(
        cipher = KeystoreCrypto(ALIAS),
        storage = PrefsBlobStorage(prefsProvider, PREF_BLOB),
        pendingStorage = PrefsBlobStorage(prefsProvider, PREF_PENDING_BLOB),
    )

    /** A fresh random key. Not stored until [save] or [savePending] is called. */
    override fun generate(): ByteArray = vault.generate()

    /** Saved key, or null if none was ever stored. Throws [KeyLostException] on permanent key loss. */
    override fun load(): ByteArray? = vault.load()

    /** Persist [key]. Throws if it could not be written, so callers never assume a key was saved. */
    override fun save(key: ByteArray) = vault.save(key)

    override fun savePending(key: ByteArray) = vault.savePending(key)

    override fun loadPending(): ByteArray? = vault.loadPending()

    override fun clearPending() = vault.clearPending()

    /** Forget the primary and pending keys and delete the Keystore wrapping key. */
    override fun clear() = vault.clear()

    private companion object {
        const val PREFS = "tdlib_db_key"
        const val PREF_BLOB = "blob"
        const val PREF_PENDING_BLOB = "pending_blob"
        const val ALIAS = "tdlib_db_key_wrapper"
    }
}
