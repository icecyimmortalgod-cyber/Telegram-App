package com.example.telegramstorage.vault.service

import android.content.Context
import android.net.Uri
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.TelegramRepository
import com.example.telegramstorage.data.VaultDisguise
import com.example.telegramstorage.vault.FileKey
import com.example.telegramstorage.vault.RemoteRef
import com.example.telegramstorage.vault.VaultCrypto
import com.example.telegramstorage.vault.VaultEntry
import com.example.telegramstorage.vault.VaultFileService
import com.example.telegramstorage.vault.VaultKeyManager
import com.example.telegramstorage.vault.VaultLockedException
import com.example.telegramstorage.vault.VaultStore
import com.example.telegramstorage.vault.VaultTempFiles
import com.example.telegramstorage.vault.crypto.PaddingInputStream
import com.example.telegramstorage.vault.crypto.RustVaultCrypto
import com.example.telegramstorage.vault.crypto.UnpaddingInputStream
import com.example.telegramstorage.vault.nativecore.NativeVaultCore
import com.example.telegramstorage.vault.vaultAad
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates Rust streaming file encryption, Telegram `InputMessageDocument` upload routing
 * (never `InputMessagePhoto`), and the encrypted local Vault index.
 *
 * - Encrypted upload artifacts live exclusively in `context.cacheDir/vault_out/<random>.dat` and are
 *   securely wiped via Rust `nativeSecureWipeFile` immediately after upload or error.
 * - Decrypted previews live exclusively in `context.cacheDir/vault_temp/` (via [VaultTempFiles]),
 *   never external storage, and are fully authenticated before any plaintext byte is returned.
 */
@Singleton
class VaultFileServiceImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val crypto: VaultCrypto,
    private val store: VaultStore,
    private val keyManager: VaultKeyManager,
    private val telegram: TelegramRepository,
    private val tempFiles: VaultTempFiles,
) : VaultFileService {

    override suspend fun protect(
        source: Uri,
        category: FileCategory,
        displayName: String,
        hideOriginal: Boolean,
    ): VaultEntry = withContext(Dispatchers.IO) {
        val vaultKey = keyManager.currentKey() ?: throw VaultLockedException()
        // Fail fast with a clear reason before spending time encrypting a file that cannot be sent.
        telegram.requireUploadAllowed()
        val entryId = UUID.randomUUID().toString()
        val aad = vaultAad(entryId)
        val fileKey = crypto.newFileKey()
        val wrappedKey = try {
            crypto.wrapFileKey(fileKey, vaultKey, aad)
        } catch (failure: Throwable) {
            fileKey.wipe()
            throw failure
        }
        var uploadDir: File? = null
        var stagedPlain: File? = null
        var encryptedFile: File? = null
        var remote: RemoteRef? = null
        try {
            val dir = File(context.cacheDir, ENCRYPTED_UPLOAD_DIR).apply {
                if (!exists() && !mkdirs()) throw IOException("Cannot create encrypted upload cache")
            }
            uploadDir = dir
            // Plain random `.dat` name: a `.enc` name would tell anyone looking that the file is encrypted.
            val remoteName = VaultDisguise.newBlobName()
            val encrypted = File(dir, remoteName)
            encryptedFile = encrypted
            val input = context.contentResolver.openInputStream(source)
                ?: throw IOException("Cannot open selected file")

            val plainSize = if (crypto is RustVaultCrypto) {
                // Stage URI stream into app-private temp storage, then encrypt directly file-to-file
                // inside Rust (64 KiB EncryptorBE32<XChaCha20Poly1305> chunks + Padmé padding).
                val srcTemp = tempFiles.newTempFile("vaultin")
                stagedPlain = srcTemp
                val copyBuf = ByteArray(IO_BUFFER_BYTES)
                try {
                    input.use { src ->
                        FileOutputStream(srcTemp).use { out ->
                            while (true) {
                                ensureActive()
                                val n = src.read(copyBuf)
                                if (n < 0) break
                                if (n > 0) out.write(copyBuf, 0, n)
                            }
                            out.flush()
                        }
                    }
                } finally {
                    copyBuf.fill(0)
                }
                crypto.encryptFile(srcTemp, encrypted, fileKey, aad)
            } else {
                input.use { src ->
                    val padded = PaddingInputStream(src)
                    encrypted.outputStream().buffered().use { dst ->
                        crypto.encryptStream(padded, dst, fileKey, aad)
                    }
                    padded.plainBytesRead
                }
            }

            // Route all encrypted Vault blobs exclusively through TDLib InputMessageDocument
            // (random `.dat` name, no caption, disableContentTypeDetection = true) — never InputMessagePhoto.
            remote = telegram.uploadVaultCiphertext(encrypted, category)
            val entry = VaultEntry(
                id = entryId,
                displayName = displayName,
                mimeType = context.contentResolver.getType(source),
                category = category,
                plainSize = plainSize,
                createdAt = System.currentTimeMillis(),
                remoteName = remoteName,
                wrappedFileKey = wrappedKey,
                thumbnail = null,
                remote = remote,
            )
            store.put(entry)
            if (hideOriginal) {
                // Best-effort removal attempted only after Telegram confirms delivery and the encrypted index is saved.
                try { context.contentResolver.delete(source, null, null) } catch (_: Exception) { /* provider may not allow deletion */ }
            }
            entry
        } catch (failure: Throwable) {
            remote?.let { ref ->
                withContext(NonCancellable) {
                    runCatching { telegram.deleteVaultCiphertext(ref) }
                }
            }
            throw failure
        } finally {
            fileKey.wipe()
            stagedPlain?.let { secureWipe(it) }
            encryptedFile?.let { secureWipe(it) }
            uploadDir?.let { dir -> if (dir.listFiles()?.isEmpty() == true) dir.delete() }
        }
    }

    /**
     * Decrypts and authenticates the entire ciphertext (every AEAD chunk tag and all trailing
     * zero-padding bytes) into `context.cacheDir/vault_temp/` (via [VaultTempFiles]) BEFORE
     * exposing any plaintext bytes to the caller. Supports both `VXE1` (Rust XChaCha20-Poly1305
     * BE32 file streaming) and legacy `AES256_GCM_HKDF_1MB` streams.
     */
    override suspend fun openDecrypted(entryId: String): InputStream = withContext(Dispatchers.IO) {
        val entry = store.get(entryId) ?: throw IOException("Vault entry not found")
        val remote = entry.remote ?: throw IOException("Vault entry has no remote copy")
        val vaultKey = keyManager.currentKey() ?: throw VaultLockedException()
        val ciphertext = telegram.downloadVaultCiphertext(remote, entry.remoteName)
        var fileKey: FileKey? = null
        var verifiedPlain: File? = null
        try {
            fileKey = crypto.unwrapFileKey(entry.wrappedFileKey, vaultKey, entry.aad)
            val staged = tempFiles.newTempFile("vaultdec")
            verifiedPlain = staged

            if (crypto is RustVaultCrypto && hasVxe1Magic(ciphertext)) {
                crypto.decryptFile(ciphertext, staged, fileKey, entry.aad)
            } else {
                val buffer = ByteArray(IO_BUFFER_BYTES)
                try {
                    ciphertext.inputStream().use { cipherIn ->
                        UnpaddingInputStream(
                            crypto.decryptingStream(cipherIn, fileKey, entry.aad),
                            entry.plainSize,
                        ).use { verifiedIn ->
                            FileOutputStream(staged).use { plainOut ->
                                while (true) {
                                    ensureActive()
                                    val count = verifiedIn.read(buffer)
                                    if (count < 0) break
                                    if (count > 0) plainOut.write(buffer, 0, count)
                                }
                                plainOut.flush()
                            }
                        }
                    }
                } finally {
                    buffer.fill(0)
                }
            }
            fileKey.wipe()
            fileKey = null
            secureWipe(ciphertext)
            val plainStream = staged.inputStream()
            object : FilterInputStream(plainStream) {
                private var closed = false
                override fun close() {
                    if (closed) return
                    closed = true
                    try { super.close() } finally { secureWipe(staged) }
                }
            }
        } catch (failure: Throwable) {
            verifiedPlain?.let { secureWipe(it) }
            secureWipe(ciphertext)
            throw failure
        } finally {
            fileKey?.wipe()
        }
    }

    override suspend fun remove(entryId: String) = withContext(Dispatchers.IO) {
        val entry = store.get(entryId) ?: return@withContext
        entry.remote?.let { telegram.deleteVaultCiphertext(it) }
        store.delete(entryId)
    }

    private fun hasVxe1Magic(file: File): Boolean {
        if (file.length() < 4L) return false
        val magic = ByteArray(4)
        file.inputStream().use { input ->
            if (input.read(magic) != 4) return false
        }
        return magic[0] == 'V'.code.toByte() &&
            magic[1] == 'X'.code.toByte() &&
            magic[2] == 'E'.code.toByte() &&
            magic[3] == '1'.code.toByte()
    }

    private fun secureWipe(file: File) {
        if (!file.exists()) return
        runCatching {
            if (NativeVaultCore.isAvailable) {
                NativeVaultCore.nativeSecureWipeFile(file.absolutePath)
            } else {
                file.delete()
            }
        }.onFailure {
            runCatching { file.delete() }
        }
    }

    private companion object {
        const val ENCRYPTED_UPLOAD_DIR = "vault_out"
        const val IO_BUFFER_BYTES = 64 * 1024
    }
}
