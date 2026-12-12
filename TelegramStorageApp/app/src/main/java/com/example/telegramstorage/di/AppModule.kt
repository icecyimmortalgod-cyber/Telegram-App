package com.example.telegramstorage.di

import android.content.Context
import com.example.telegramstorage.api.TdTransport
import com.example.telegramstorage.api.TdlibClient
import com.example.telegramstorage.data.AppDatabase
import com.example.telegramstorage.data.EncryptedDatabase
import com.example.telegramstorage.data.TelegramRepository
import com.example.telegramstorage.release.LibraryMetadataStore
import com.example.telegramstorage.release.RecycleBinStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.SupervisorJob
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): AppDatabase =
        // SQLCipher-encrypted Room database; moves an old plaintext file over on first run.
        // Migrations and the deliberate destructive fallback are set up inside EncryptedDatabase.
        EncryptedDatabase.open(context)

    @Provides
    @Singleton
    fun provideTdTransport(): TdTransport = TdlibClient()

    @Provides
    @Singleton
    fun provideRepository(
        database: AppDatabase,
        transport: TdTransport,
        @ApplicationContext context: Context,
        releaseMetadata: LibraryMetadataStore,
        recycleBin: RecycleBinStore,
    ): TelegramRepository {
        return TelegramRepository(database, transport, context, releaseMetadata, recycleBin)
    }

    @Provides
    @Singleton
    fun provideCoroutineScope(): CoroutineScope =
        // SupervisorJob: one failing child must not cancel the scope and silently kill every later
        // launch (e.g. AuthService.restart()). The handler logs the failure instead of crashing.
        CoroutineScope(
            Dispatchers.Main + SupervisorJob() +
                CoroutineExceptionHandler { _, e -> android.util.Log.e("AppScope", "Uncaught coroutine failure (${e.javaClass.simpleName})") },
        )
}
