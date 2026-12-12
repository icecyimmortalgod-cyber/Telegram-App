package com.example.telegramstorage.di

import com.example.telegramstorage.data.TelegramRepository
import com.example.telegramstorage.vault.VaultCrypto
import com.example.telegramstorage.vault.VaultFileService
import com.example.telegramstorage.vault.VaultKeyManager
import com.example.telegramstorage.vault.VaultPanic
import com.example.telegramstorage.vault.VaultStore
import com.example.telegramstorage.vault.VaultTempFiles
import com.example.telegramstorage.vault.crypto.RustVaultCrypto
import com.example.telegramstorage.vault.keys.UnlockAlertSink
import com.example.telegramstorage.vault.keys.VaultKeyManagerImpl
import com.example.telegramstorage.vault.panic.VaultPanicImpl
import com.example.telegramstorage.vault.panic.VaultTempFilesImpl
import com.example.telegramstorage.vault.service.VaultFileServiceImpl
import com.example.telegramstorage.vault.store.VaultStoreImpl
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Production bindings for the Vault backed by the Rust `libvault_crypto.so` engine. */
@Module
@InstallIn(SingletonComponent::class)
object VaultModule {
    @Provides @Singleton
    fun provideUnlockAlertSink(repository: TelegramRepository): UnlockAlertSink =
        UnlockAlertSink { failedCount, atWallMs -> repository.sendVaultSecurityAlert(failedCount, atWallMs) }

    @Provides @Singleton
    fun provideVaultKeyManager(impl: VaultKeyManagerImpl): VaultKeyManager = impl

    @Provides @Singleton
    fun provideVaultCrypto(impl: RustVaultCrypto): VaultCrypto = impl

    @Provides @Singleton
    fun provideVaultStore(impl: VaultStoreImpl): VaultStore = impl

    @Provides @Singleton
    fun provideVaultTempFiles(impl: VaultTempFilesImpl): VaultTempFiles = impl

    @Provides @Singleton
    fun provideVaultFileService(impl: VaultFileServiceImpl): VaultFileService = impl

    @Provides @Singleton
    fun provideVaultPanic(impl: VaultPanicImpl): VaultPanic = impl
}
