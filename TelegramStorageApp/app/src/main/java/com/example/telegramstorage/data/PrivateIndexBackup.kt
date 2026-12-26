package com.example.telegramstorage.data

import android.content.Context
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
    private val cipher by lazy { KeystoreCrypto(KEY_ALIAS) }

    @Synchronized
    fun exists(): Boolean = file.isFile && file.length() > 0

    @Synchronized
    fun append(entry: PrivateIndexEntry) {
        runCatching { file.appendText(cipher.encrypt(PrivateIndexBackupFormat.encode(entry)) + "\n") }
    }

    /** Replaces the whole backup with [rows] (used once, to cover rows written before the backup existed). */
    @Synchronized
    fun replaceAll(rows: List<PrivateIndexEntry>) {
        runCatching {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(rows.joinToString("") { cipher.encrypt(PrivateIndexBackupFormat.encode(it)) + "\n" })
            if (!tmp.renameTo(file)) { tmp.delete() }
        }
    }

    /** Every row that can still be read. A line that cannot be opened is skipped, never fatal. */
    @Synchronized
    fun readAll(): List<PrivateIndexEntry> {
        if (!file.isFile) return emptyList()
        return runCatching {
            file.readLines().mapNotNull { line ->
                if (line.isBlank()) null else runCatching { PrivateIndexBackupFormat.decode(cipher.decrypt(line)) }.getOrNull()
            }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun wipe() {
        runCatching { file.delete() }
        runCatching { File(file.path + ".tmp").delete() }
        runCatching { cipher.deleteKey() }
    }

    private companion object {
        const val KEY_ALIAS = "private_index_backup_key"
    }
}
