package com.example.telegramstorage.backup

/** One file found while walking a backed-up folder. */
data class FolderEntry(val docId: String, val name: String, val mime: String, val size: Long, val lastModified: Long)

/** Which files of a folder still need to be queued. Pure logic, unit-tested. */
object FolderBackupLogic {
    /** Telegram's limit for a normal account. */
    const val MAX_FILE_BYTES = 2_000_000_000L

    /** A file changed this recently may still be written to (a download in progress), so it waits for the next run. */
    const val SETTLE_MS = 15_000L

    const val BATCH = 200

    private val partialSuffixes = listOf(".tmp", ".part", ".crdownload", ".download", ".temp", ".cache")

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
    fun select(entries: List<FolderEntry>, watermark: Long, nowMs: Long, limit: Int = BATCH): List<FolderEntry> =
        entries.filter { isBackupCandidate(it) && it.lastModified >= watermark && it.lastModified <= nowMs - SETTLE_MS }
            .sortedWith(compareBy({ it.lastModified }, { it.docId }))
            .take(limit)

    /** The new watermark after [queued] files were handed to the upload queue; unchanged when nothing was queued. */
    fun nextWatermark(old: Long, queued: List<FolderEntry>): Long = maxOf(old, queued.maxOfOrNull { it.lastModified } ?: old)
}
