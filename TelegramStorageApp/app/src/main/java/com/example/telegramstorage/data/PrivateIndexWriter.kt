package com.example.telegramstorage.data

import androidx.room.withTransaction
import javax.inject.Inject

class PrivateIndexWriter @Inject constructor(
    private val database: AppDatabase,
    private val indexDao: PrivateIndexDao,
    private val ledgerDao: PrivateSentLedgerDao,
) {
    suspend fun record(
        fingerprint: String,
        messageId: Long,
        chatId: Long,
        labels: List<String>,
        score: Float,
        durationMs: Long,
        thumb: String?,
        scannerVersion: Int = 0,
    ): Boolean = database.withTransaction {
        if (ledgerDao.count(fingerprint) > 0) return@withTransaction false
        ledgerDao.insert(PrivateSentEntry(fingerprint, System.currentTimeMillis()))
        val codes = labels.map { it.trim() }.filter { it.isNotEmpty() && it.none(Char::isWhitespace) }.distinct()
        indexDao.insert(
            PrivateIndexEntry(
                messageId = messageId,
                chatId = chatId,
                labels = codes.joinToString(" "),
                score = score,
                durationMs = durationMs,
                indexedAt = System.currentTimeMillis(),
                thumbPath = thumb,
                scannerVersion = scannerVersion,
            ),
        ) != -1L
    }
}
