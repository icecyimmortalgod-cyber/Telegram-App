package com.example.telegramstorage.data

import com.example.telegramstorage.scan.LabelTaxonomy
import javax.inject.Inject
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

data class PrivateHistoryItem(
    val chatId: Long,
    val messageId: Long,
    val caption: String,
    val durationMs: Long,
)

interface PrivateHistorySource {
    suspend fun page(fromMessageId: Long, limit: Int): List<PrivateHistoryItem>
}

data class RebuildResult(val scanned: Int, val added: Int)

class PrivateIndexRebuild @Inject constructor(
    private val source: PrivateHistorySource,
    private val indexDao: PrivateIndexDao,
    private val writer: PrivateIndexWriter,
) {
    suspend fun run(onProgress: (scanned: Int, added: Int) -> Unit = { _, _ -> }): RebuildResult {
        var cursor = 0L
        var scanned = 0
        var added = 0
        while (true) {
            coroutineContext.ensureActive()
            val page = source.page(cursor, PAGE)
            if (page.isEmpty()) break
            for (item in page) {
                coroutineContext.ensureActive()
                scanned++
                val codes = LabelTaxonomy.fromCaption(item.caption).map { it.code }
                if (codes.isNotEmpty() && indexDao.countByMessage(item.chatId, item.messageId) == 0) {
                    val fingerprint = PrivateIdentity.hash("index:${item.chatId}:${item.messageId}", 0L, 0L)
                    if (writer.record(fingerprint, item.messageId, item.chatId, codes, 0f, item.durationMs, null)) added++
                }
            }
            onProgress(scanned, added)
            val oldest = page.minOf { it.messageId }
            if (cursor != 0L && oldest >= cursor) break
            cursor = oldest
        }
        return RebuildResult(scanned, added)
    }

    private companion object {
        const val PAGE = 100
    }
}
