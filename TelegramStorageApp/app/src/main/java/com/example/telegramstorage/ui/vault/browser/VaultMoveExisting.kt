package com.example.telegramstorage.ui.vault.browser

import android.content.Context
import android.net.Uri
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.vault.VaultFileService
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Entry point for a host screen to move a selected content Uri into the Vault. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface VaultMoveEntryPoint {
    fun vaultFileService(): VaultFileService
}

suspend fun moveExistingFileIntoVault(
    context: Context,
    uri: Uri,
    category: FileCategory,
    displayName: String,
    hideOriginal: Boolean = true,
) = EntryPointAccessors.fromApplication(context, VaultMoveEntryPoint::class.java)
    .vaultFileService().protect(uri, category, displayName, hideOriginal)
