package com.example.telegramstorage.api

import com.example.telegramstorage.data.LocalAccountDataCleaner
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * What [AuthService] needs from secure storage and account lifecycle cleanup, as interfaces so
 * tests can supply in-memory fakes instead of the Android Keystore or Room.
 */
interface DatabaseKeys {
    /** A fresh random key. Not stored until [save] or [savePending] is called. */
    fun generate(): ByteArray

    /** Saved key, or null if none was ever stored. Throws [KeyLostException] on permanent key loss. */
    fun load(): ByteArray?

    fun save(key: ByteArray)

    /** Stage a replacement key before re-encrypting a legacy database. */
    fun savePending(key: ByteArray) = Unit

    /** Load a staged key left by an interrupted encryption upgrade, or null if none exists. */
    fun loadPending(): ByteArray? = null

    /** Clear any staged key without touching the primary key. */
    fun clearPending() = Unit

    fun clear()
}

interface ApiCredentials {
    data class Credentials(val apiId: Int, val apiHash: String)

    fun load(): Credentials?

    fun save(apiId: Int, apiHash: String)

    fun clear()
}

/** Clears per-account local caches (Room rows, channel mappings, sync state) on logout or account switch. */
interface AccountDataCleaner {
    /** Runs while still signed in, for what can only be removed from Telegram before logging out. */
    suspend fun beforeLogout() = Unit

    suspend fun clearAccountData()
}

object NoOpAccountDataCleaner : AccountDataCleaner {
    override suspend fun clearAccountData() = Unit
}

@Module
@InstallIn(SingletonComponent::class)
abstract class AuthDependenciesModule {
    @Binds
    abstract fun databaseKeys(impl: DatabaseKeyStore): DatabaseKeys

    @Binds
    abstract fun apiCredentials(impl: CredentialStore): ApiCredentials

    @Binds
    abstract fun accountDataCleaner(impl: LocalAccountDataCleaner): AccountDataCleaner
}
