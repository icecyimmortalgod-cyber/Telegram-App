package com.example.telegramstorage.search

import android.net.Uri
import com.example.telegramstorage.data.PrivateIndexBackup
import com.example.telegramstorage.data.PrivateIndexDao
import com.example.telegramstorage.data.PrivateIndexEntry
import javax.inject.Inject

data class PrivateHit(
    val messageId: Long,
    val chatId: Long,
    val labels: List<String>,
    val score: Float,
    val thumbPath: String?,
    val indexedAt: Long,
)

/** What kind of item a hit is. The index stores a duration only for videos. */
enum class PrivateKind { ANY, VIDEO, IMAGE }

/** Optional narrowing of a search: indexed between [fromMs] and [toMs] (inclusive, either may be null) and/or by [kind]. */
data class PrivateSearchFilter(
    val fromMs: Long? = null,
    val toMs: Long? = null,
    val kind: PrivateKind = PrivateKind.ANY,
) {
    fun accepts(row: PrivateIndexEntry): Boolean =
        (fromMs == null || row.indexedAt >= fromMs) &&
            (toMs == null || row.indexedAt <= toMs) &&
            when (kind) {
                PrivateKind.ANY -> true
                PrivateKind.VIDEO -> row.durationMs > 0
                PrivateKind.IMAGE -> row.durationMs <= 0
            }
}

/** Quick date windows for the search chips; each counts back from now. */
enum class PrivateDateRange(private val windowMs: Long?) {
    ANY(null), DAY(24L * 3_600_000L), WEEK(7L * 24L * 3_600_000L), MONTH(30L * 24L * 3_600_000L);

    fun filter(kind: PrivateKind, now: Long): PrivateSearchFilter =
        PrivateSearchFilter(fromMs = windowMs?.let { now - it }, kind = kind)
}

class PrivateSearchRepository @Inject constructor(
    private val dao: PrivateIndexDao,
    private val backup: PrivateIndexBackup,
) {
    @Volatile private var backupChecked = false
    @Volatile private var rewriteTried = false

    /**
     * Once per run: an empty index is refilled from the encrypted backup (the database was recreated),
     * and an index that has no backup yet gets one (rows written before the backup existed). If an earlier
     * write to the backup failed, it is rewritten once per run from the database and the old backup together,
     * never from the database alone: the backup may hold labels that the database lost.
     */
    private suspend fun syncBackup() {
        val rewrite = backup.needsRewrite() && !rewriteTried
        if (backupChecked && !rewrite) return
        try {
            if (dao.count() == 0) {
                for (row in backup.readAll()) dao.insert(row.copy(id = 0L))
            } else if (!backup.exists()) {
                backup.replaceAll(dao.all())
            } else if (rewrite) {
                rewriteTried = true
                backup.replaceAll((dao.all() + backup.readAll()).distinctBy { it.chatId to it.messageId })
            }
            backupChecked = true
        } catch (e: android.database.sqlite.SQLiteException) {
            // Unreadable database: search() handles it below.
        }
    }

    /**
     * Finds Private items by label words (see [QueryParser]) and the optional [filter]. If the local index
     * cannot be read (a damaged database file), it is emptied so the next rebuild starts clean, and the
     * search returns nothing instead of crashing.
     */
    suspend fun search(q: String, filter: PrivateSearchFilter = PrivateSearchFilter()): List<PrivateHit> {
        val groups = QueryParser.parse(q)
        if (groups.isEmpty()) return emptyList()
        syncBackup()
        val rows = try {
            dao.search(groups.flatten())
        } catch (e: android.database.sqlite.SQLiteException) {
            runCatching { dao.clear() }
            backupChecked = false // the next search refills the emptied index from the encrypted backup
            return emptyList()
        }
        return rank(rows, groups, filter)
    }

    fun deepLink(hit: PrivateHit): Uri = Uri.parse(deepLinkText(hit))

    internal companion object {
        const val LIMIT = 200

        fun deepLinkText(hit: PrivateHit): String =
            "tg://openmessage?chat_id=${hit.chatId}&message_id=${hit.messageId}"

        fun rank(
            rows: List<PrivateIndexEntry>,
            groups: List<List<String>>,
            filter: PrivateSearchFilter = PrivateSearchFilter(),
        ): List<PrivateHit> =
            rows.asSequence()
                .filter(filter::accepts)
                .map { it to it.labels.split(' ').filter(String::isNotEmpty).toSet() }
                .filter { (_, have) -> groups.all { group -> group.any { it in have } } }
                .sortedWith(
                    compareByDescending<Pair<PrivateIndexEntry, Set<String>>> { it.first.score }
                        .thenByDescending { it.first.indexedAt },
                )
                .take(LIMIT)
                .map { (row, have) ->
                    PrivateHit(row.messageId, row.chatId, have.toList(), row.score, row.thumbPath, row.indexedAt)
                }
                .toList()
    }
}
