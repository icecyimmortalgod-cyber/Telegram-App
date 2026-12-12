package com.example.telegramstorage.api

import android.content.SharedPreferences

/** [BlobStorage] backed by one SharedPreferences string. */
class PrefsBlobStorage(
    private val prefs: () -> SharedPreferences,
    private val key: String,
) : BlobStorage {
    override fun read(): String? = prefs().getString(key, null)
    override fun write(blob: String): Boolean = prefs().edit().putString(key, blob).commit()
    override fun clear() {
        prefs().edit().remove(key).commit()
    }
}

/** [LegacyCredentialSource] backed by the old plain-text `tdlib_auth` preferences. */
class PrefsLegacyCredentialSource(
    private val prefs: () -> SharedPreferences,
    private val idKey: String,
    private val hashKey: String,
) : LegacyCredentialSource {
    override val apiId: Int get() = prefs().getInt(idKey, 0)
    override val apiHash: String? get() = prefs().getString(hashKey, null)
    override fun clear() {
        prefs().edit().clear().commit()
    }
}
