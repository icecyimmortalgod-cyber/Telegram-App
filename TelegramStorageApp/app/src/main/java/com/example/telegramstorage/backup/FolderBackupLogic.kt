package com.example.telegramstorage.backup

import com.example.telegramstorage.data.FileCategory

/** One file found while walking a backed-up folder. */
data class FolderEntry(val docId: String, val name: String, val mime: String, val size: Long, val lastModified: Long)

/** What a backed-up folder includes. Photos = images, videos, and everything else (documents, PDFs, other files). */
data class FolderConfig(val photos: Boolean = true, val videos: Boolean = true, val other: Boolean = true) {
    fun allows(category: FileCategory): Boolean = when (category) {
        FileCategory.IMAGES -> photos
        FileCategory.VIDEOS -> videos
        else -> other
    }

    fun encode(): String = listOf(photos, videos, other).joinToString("") { if (it) "1" else "0" }

    companion object {
        fun decode(text: String?): FolderConfig =
            if (text == null || text.length < 3) FolderConfig() else FolderConfig(text[0] == '1', text[1] == '1', text[2] == '1')
    }
}

/** What happened the last times a folder was checked, for the backup report. */
data class FolderStats(val lastRunAt: Long, val found: Int, val queuedLast: Int, val queuedTotal: Int, val error: String?)

/** Which files of a folder still need to be queued. Pure logic, unit-tested. */
object FolderBackupLogic {
    /** Telegram's limit for a normal account. */
    const val MAX_FILE_BYTES = 2_000_000_000L

    /** A file changed this recently may still be written to (a download in progress), so it waits for the next run. */
    const val SETTLE_MS = 15_000L

    const val BATCH = 200

    private val partialSuffixes = listOf(".tmp", ".part", ".crdownload", ".download", ".temp", ".cache")

    /** Category of a file from its type, or from its extension when the type says nothing. */
    fun categoryOf(e: FolderEntry): FileCategory {
        val byMime = FileCategory.fromMimeType(e.mime)
        return if (byMime == FileCategory.OTHER || e.mime == "application/octet-stream") FileCategory.fromExtension(e.name) else byMime
    }

    fun isBackupCandidate(e: FolderEntry): Boolean {
        if (e.mime == "vnd.android.document/directory") return false
        if (e.name.startsWith(".")) return false // hidden files such as .nomedia or .thumbnails
        val lower = e.name.lowercase()
        if (partialSuffixes.any { lower.endsWith(it) }) return false
        return e.size in 1..MAX_FILE_BYTES
    }

    /**
     * Files at or after [watermark] (so a file sharing the last timestamp is never skipped), settled for
     * [SETTLE_MS], oldest first, at most [limit].
     */
    fun select(
        entries: List<FolderEntry>,
        watermark: Long,
        nowMs: Long,
        limit: Int = BATCH,
        config: FolderConfig = FolderConfig(),
    ): List<FolderEntry> =
        entries.filter {
            isBackupCandidate(it) && config.allows(categoryOf(it)) &&
                it.lastModified >= watermark && it.lastModified <= nowMs - SETTLE_MS
        }
            .sortedWith(compareBy({ it.lastModified }, { it.docId }))
            .take(limit)

    /** The new watermark after [queued] files were handed to the upload queue; unchanged when nothing was queued. */
    fun nextWatermark(old: Long, queued: List<FolderEntry>): Long = maxOf(old, queued.maxOfOrNull { it.lastModified } ?: old)
}
