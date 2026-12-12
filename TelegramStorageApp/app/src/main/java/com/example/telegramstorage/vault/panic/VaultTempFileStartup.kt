package com.example.telegramstorage.vault.panic

import android.app.Application
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/** Small integration hook so temp plaintext left by a killed process is wiped during app startup. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface VaultTempFileStartupEntryPoint {
    fun vaultTempFileLockWatcher(): VaultTempFileLockWatcher
}

object VaultTempFileStartup {
    fun start(application: Application) {
        EntryPointAccessors.fromApplication(application, VaultTempFileStartupEntryPoint::class.java)
            .vaultTempFileLockWatcher()
            .start()
    }
}
