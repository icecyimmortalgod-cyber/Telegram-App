package com.example.telegramstorage.vault.offline

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.example.telegramstorage.data.TelegramRepository
import com.example.telegramstorage.data.VaultDisguise
import com.example.telegramstorage.vault.VaultCrypto
import com.example.telegramstorage.vault.VaultEntry
import com.example.telegramstorage.vault.VaultKeyManager
import com.example.telegramstorage.vault.VaultLockedException
import com.example.telegramstorage.vault.VaultStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Save offline / Bring back for Vault files.
 *
 * Save offline writes a `.vd` copy (see [VaultOfflineCodec]) of one Vault file to a place the user
 * picks. It is encrypted end to end already: the blob that sits in Telegram, plus the entry's details
 * sealed under the Vault key. Bring back reads a `.vd`, uploads the blob to the Vault channel of
 * whatever Telegram account is signed in now, and restores the entry in the Vault list. That is how
 * the Vault survives a banned or lost Telegram account: restore the keys on the new phone or account
 * (passphrase + recovery code, with the offline recovery bundle), unlock, then Bring back each `.vd`.
 *
 * Both need the Vault unlocked. Nothing here logs a name, a path or a URI.
 */
@Singleton
class VaultOfflineService @Inject constructor(
    @ApplicationContext private val context: Context,
    private val crypto: VaultCrypto,
    private val store: VaultStore,
    private val keyManager: VaultKeyManager,
    private val telegram: TelegramRepository,
) {
    /** Writes a `.vd` of [entryId] to [target] (a document the user just created). Deletes it again on failure. */
    suspend fun saveOffline(entryId: String, target: Uri) = withContext(Dispatchers.IO) {
        val key = keyManager.currentKey() ?: throw VaultLockedException()
        val entry = store.get(entryId) ?: throw IOException("Vault entry not found")
        val remote = entry.remote ?: throw IOException("This file has no copy in Telegram to save")
        val ciphertext = telegram.downloadVaultCiphertext(remote, entry.remoteName)
        try {
            val record = VaultOfflineCodec.Record(
                entry.id, entry.displayName, entry.mimeType, entry.category,
                entry.plainSize, entry.createdAt, entry.wrappedFileKey,
            )
            val plain = VaultOfflineCodec.encodeRecord(record)
            val sealed = try {
                crypto.sealBlob(plain, key, VaultOfflineCodec.RECORD_AAD)
            } finally {
                plain.fill(0)
            }
            try {
                val out = context.contentResolver.openOutputStream(target, "w")
                    ?: throw IOException("Cannot write to the chosen place")
                out.buffered().use { dst ->
                    VaultOfflineCodec.writeHeader(dst, sealed, ciphertext.length())
                    ciphertext.inputStream().use { src ->
                        val buffer = ByteArray(BUFFER)
                        while (true) {
                            ensureActive()
                            val n = src.read(buffer)
                            if (n < 0) break
                            dst.write(buffer, 0, n)
                        }
                    }
                }
            } catch (failure: Throwable) {
                withContext(NonCancellable) { runCatching { DocumentsContract.deleteDocument(context.contentResolver, target) } }
                throw failure
            }
        } finally {
            ciphertext.delete()
        }
    }

    /**
     * Restores the Vault file held in [source]. Fails with the Vault's tamper error when the file was
     * made with a different Vault key. Returns the restored entry (name included, never logged).
     */
    suspend fun bringBack(source: Uri): VaultEntry = withContext(Dispatchers.IO) {
        val key = keyManager.currentKey() ?: throw VaultLockedException()
        telegram.requireUploadAllowed()
        val dir = File(context.cacheDir, "vault_out").apply {
            if (!exists() && !mkdirs()) throw IOException("Cannot create encrypted upload cache")
        }
        // A fresh random blob name: the old one belongs to the old channel and is never reused.
        val remoteName = VaultDisguise.newBlobName()
        val blob = File(dir, remoteName)
        var uploaded: com.example.telegramstorage.vault.RemoteRef? = null
        try {
            val record = (context.contentResolver.openInputStream(source) ?: throw IOException("Cannot open the offline file")).buffered().use { input ->
                val header = VaultOfflineCodec.readHeader(input)
                val plain = crypto.openBlob(header.sealedRecord, key, VaultOfflineCodec.RECORD_AAD)
                val decoded = try {
                    VaultOfflineCodec.decodeRecord(plain)
                } finally {
                    plain.fill(0)
                }
                blob.outputStream().buffered().use { dst ->
                    val buffer = ByteArray(BUFFER)
                    var left = header.cipherLength
                    while (left > 0) {
                        ensureActive()
                        val n = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                        if (n < 0) throw IOException("The offline file is incomplete")
                        dst.write(buffer, 0, n)
                        left -= n
                    }
                }
                if (input.read() != -1) throw IOException("Invalid offline file")
                decoded
            }
            val previous = store.get(record.id)?.remote
            val remote = telegram.uploadVaultCiphertext(blob, record.category)
            uploaded = remote
            val entry = VaultEntry(
                id = record.id,
                displayName = record.displayName,
                mimeType = record.mimeType,
                category = record.category,
                plainSize = record.plainSize,
                createdAt = record.createdAt,
                remoteName = remoteName,
                wrappedFileKey = record.wrappedFileKey,
                thumbnail = null,
                remote = remote,
            )
            store.put(entry)
            uploaded = null // saved: nothing to roll back
            // The same file was already in the Vault: its old Telegram copy is now replaced, so remove it (best effort).
            if (previous != null && previous != remote) runCatching { telegram.deleteVaultCiphertext(previous) }
            entry
        } catch (failure: Throwable) {
            uploaded?.let { ref -> withContext(NonCancellable) { runCatching { telegram.deleteVaultCiphertext(ref) } } }
            throw failure
        } finally {
            blob.delete()
        }
    }

    /** A random file name for a new `.vd`: it says nothing about the file inside. */
    fun newOfflineFileName(): String = UUID.randomUUID().toString().take(12) + "." + VaultOfflineCodec.EXTENSION

    private companion object {
        const val BUFFER = 64 * 1024
    }
}
