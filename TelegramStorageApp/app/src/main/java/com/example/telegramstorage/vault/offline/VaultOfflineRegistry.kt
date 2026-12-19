package com.example.telegramstorage.vault.offline

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Remembers where this app has written `.vd` copies, so "Wipe all offline copies" and the panic button
 * can delete them. It stores only the document addresses (random ids chosen by the file picker), never a
 * file name or anything about the content. A copy deleted by hand from the phone's own storage is dropped
 * from the list at the next wipe. One in a cloud folder stays listed until the provider confirms it is gone
 * (see [OfflineWipeRules]).
 */
@Singleton
class VaultOfflineRegistry @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun add(uri: String) {
        prefs.edit().putStringSet(KEY, all() + uri).apply()
    }

    @Synchronized
    fun remove(uri: String) {
        prefs.edit().putStringSet(KEY, all() - uri).apply()
    }

    @Synchronized
    fun all(): Set<String> = prefs.getStringSet(KEY, emptySet()).orEmpty().toSet()

    @Synchronized
    fun clear() {
        prefs.edit().remove(KEY).apply()
    }

    private companion object {
        const val PREFS = "vault_offline_copies"
        const val KEY = "uris"
    }
}
