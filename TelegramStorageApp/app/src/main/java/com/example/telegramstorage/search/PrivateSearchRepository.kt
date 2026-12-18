package com.example.telegramstorage.search

import android.net.Uri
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

class PrivateSearchRepository @Inject constructor(private val dao: PrivateIndexDao) {

    suspend fun search(q: String): List<PrivateHit> {
        val groups = QueryParser.parse(q)
        if (groups.isEmpty()) return emptyList()
        return rank(dao.search(groups.flatten()), groups)
    }

    fun deepLink(hit: PrivateHit): Uri = Uri.parse(deepLinkText(hit))

    internal companion object {
        const val LIMIT = 200

        fun deepLinkText(hit: PrivateHit): String =
            "tg://openmessage?chat_id=${hit.chatId}&message_id=${hit.messageId}"

        fun rank(rows: List<PrivateIndexEntry>, groups: List<List<String>>): List<PrivateHit> =
            rows.asSequence()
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
