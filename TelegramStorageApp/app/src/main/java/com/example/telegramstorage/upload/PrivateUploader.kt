package com.example.telegramstorage.upload

import com.example.telegramstorage.data.PrivateIndexWriter
import com.example.telegramstorage.data.PrivateSentEntry
import com.example.telegramstorage.data.PrivateSentLedgerDao
import com.example.telegramstorage.scan.Label
import javax.inject.Inject
import kotlinx.coroutines.CancellationException

data class PrivateSend(val messageId: Long, val chatId: Long, val durationMs: Long)

data class PrivateScan(val score: Float, val version: Int)

class PrivateUploader @Inject constructor(
    private val writer: PrivateIndexWriter,
    private val ledger: PrivateSentLedgerDao,
) {
    suspend fun onSent(fingerprint: String, sent: PrivateSend, labels: List<Label>, scan: PrivateScan? = null) {
        val recorded = labels.isNotEmpty() && try {
            writer.record(
                fingerprint = fingerprint,
                messageId = sent.messageId,
                chatId = sent.chatId,
                labels = labels.map { it.code },
                score = scan?.score ?: 0f,
                durationMs = sent.durationMs,
                thumb = null,
                scannerVersion = scan?.version ?: 0,
            )
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        if (!recorded) ledger.insert(PrivateSentEntry(fingerprint, System.currentTimeMillis()))
    }
}
