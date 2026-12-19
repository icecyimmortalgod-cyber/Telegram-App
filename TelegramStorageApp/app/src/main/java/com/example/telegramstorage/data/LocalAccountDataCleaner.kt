package com.example.telegramstorage.data

import android.content.Context
import com.example.telegramstorage.api.AccountDataCleaner
import com.example.telegramstorage.release.LibraryMetadataStore
import com.example.telegramstorage.release.RecycleBinStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Wipes per-account local caches (Room metadata, queued uploads, category channel ids, sync
 * watermarks, account flags, recycle bin, and library labels) whenever the user logs out,
 * switches Telegram accounts, or resets local data.
 */
@Singleton
class LocalAccountDataCleaner @Inject constructor(
    private val database: AppDatabase,
    @ApplicationContext private val context: Context,
    private val releaseMetadata: LibraryMetadataStore,
    private val recycleBin: RecycleBinStore,
    private val linkShares: LinkShareManager,
    private val indexBackup: PrivateIndexBackup,
) : AccountDataCleaner {
    override suspend fun beforeLogout() = linkShares.deleteAll()

    override suspend fun clearAccountData() = withContext(Dispatchers.IO) {
        database.telegramFileDao().deleteAll()
        database.pendingUploadDao().deleteAll()
        database.privateSentLedgerDao().clear()
        database.privateIndexDao().clear()
        indexBackup.wipe()
        context.getSharedPreferences(PREFS_CHANNELS, Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(PREFS_SYNC, Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(PREFS_ACCOUNT, Context.MODE_PRIVATE).edit().clear().commit()
        Favourites.clear(context)
        recycleBin.clearAll()
        releaseMetadata.clearAll()
        linkShares.clearLocal()
        Unit
    }

    private companion object {
        const val PREFS_CHANNELS = "category_channels"
        const val PREFS_SYNC = "sync_state"
        const val PREFS_ACCOUNT = "account_info"
    }
}
