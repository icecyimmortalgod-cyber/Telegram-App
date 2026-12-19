package com.example.telegramstorage.data

import android.content.Context
import android.util.Log
import com.example.telegramstorage.api.KeystoreCrypto
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Plain text form of one index row inside the backup. Pure Kotlin so it can be unit tested. */
object PrivateIndexBackupFormat {
    private const val SEP = "\t"
    private const val FIELDS = 7

    fun encode(e: PrivateIndexEntry): ByteArray =
        listOf(e.chatId, e.messageId, e.labels, e.score, e.durationMs, e.indexedAt, e.scannerVersion)
            .joinToString(SEP).toByteArray(Charsets.UTF_8)

    /**
     * One backup line. Every line starts with a newline, so a write cut short by a crash can only damage
     * its own line: the next line starts fresh instead of being glued to the broken tail.
     */
    fun frame(encryptedLine: String): String = "\n" + encryptedLine

    /** The non-blank lines of the backup text, damaged tails included (they fail to decrypt and are skipped). */
    fun lines(text: String): List<String> = text.split('\n').filter { it.isNotBlank() }

    /** The row, or null when the bytes are not a valid row. The thumbnail path is never kept. */
    fun decode(bytes: ByteArray): PrivateIndexEntry? {
        val p = bytes.toString(Charsets.UTF_8).split(SEP)
        if (p.size != FIELDS) return null
        return PrivateIndexEntry(
            chatId = p[0].toLongOrNull() ?: return null,
            messageId = p[1].toLongOrNull() ?: return null,
            labels = p[2],
            score = p[3].toFloatOrNull() ?: return null,
            durationMs = p[4].toLongOrNull() ?: return null,
            indexedAt = p[5].toLongOrNull() ?: return null,
            thumbPath = null,
            scannerVersion = p[6].toIntOrNull() ?: return null,
        )
    }
}

/**
 * An encrypted copy of the Private index, kept outside the database. Private items carry no caption,
 * so their labels exist only in the local database; if that database is ever recreated (a failed
 * upgrade, a damaged file, a lost database key) the labels would be gone for good. Each index row is
 * also appended here, one line per row, each line locked with its own Android Keystore key
 * (separate from the database key). The index is refilled from this file when it is found empty.
 *
 * Wiped, key included, whenever the account data is cleared (see [LocalAccountDataCleaner]).
 * Holds only label codes, scores, times and message ids: no file names, paths or thumbnails.
 */
@Singleton
class PrivateIndexBackup @Inject constructor(@ApplicationContext context: Context) {
    private val file = File(context.filesDir, "private_index.bak")
    private val dirtyMarker = File(context.filesDir, "private_index.bak.dirty")
    private val cipher by lazy { KeystoreCrypto(KEY_ALIAS) }
    @Volatile private var dirtyInMemory = false

    /**
     * True when a write to the backup failed (disk full, Keystore problem) and the file may be missing rows.
     * Kept as a marker file as well, so it survives a restart. The Private search then rewrites the backup
     * from the database and the old backup together (see PrivateSearchRepository).
     */
    fun needsRewrite(): Boolean = dirtyInMemory || dirtyMarker.exists()

    private fun markDirty(error: Throwable) {
        dirtyInMemory = true
        runCatching { dirtyMarker.writeText("1") }
        Log.w(TAG, "Private index backup write failed (${error.javaClass.simpleName})") // never the row or any label
    }

    private fun clearDirty() {
        dirtyInMemory = false
        runCatching { dirtyMarker.delete() }
    }

    @Synchronized
    fun exists(): Boolean = file.isFile && file.length() > 0

    @Synchronized
    fun append(entry: PrivateIndexEntry) {
        try {
            file.appendText(PrivateIndexBackupFormat.frame(cipher.encrypt(PrivateIndexBackupFormat.encode(entry))))
        } catch (e: Exception) {
            markDirty(e)
        }
    }

    /** Replaces the whole backup with [rows] (used once, to cover rows written before the backup existed). */
    @Synchronized
    fun replaceAll(rows: List<PrivateIndexEntry>) {
        try {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(rows.joinToString("") { PrivateIndexBackupFormat.frame(cipher.encrypt(PrivateIndexBackupFormat.encode(it))) })
            if (tmp.renameTo(file)) {
                clearDirty()
            } else {
                tmp.delete()
                markDirty(java.io.IOException("rename failed"))
            }
        } catch (e: Exception) {
            markDirty(e)
        }
    }

    /** Every row that can still be read. A line that cannot be opened is skipped, never fatal. */
    @Synchronized
    fun readAll(): List<PrivateIndexEntry> {
        if (!file.isFile) return emptyList()
        return runCatching {
            PrivateIndexBackupFormat.lines(file.readText()).mapNotNull { line ->
                runCatching { PrivateIndexBackupFormat.decode(cipher.decrypt(line)) }.getOrNull()
            }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun wipe() {
        runCatching { file.delete() }
        runCatching { File(file.path + ".tmp").delete() }
        clearDirty()
        runCatching { cipher.deleteKey() }
    }

    private companion object {
        const val KEY_ALIAS = "private_index_backup_key"
        const val TAG = "PrivateIndexBackup"
    }
}
