package com.example.telegramstorage.data

import com.example.telegramstorage.api.TD_ERROR_WIFI_LOST
import com.example.telegramstorage.api.TdError
import com.example.telegramstorage.api.TdTransport
import com.example.telegramstorage.api.sendRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi
import java.util.concurrent.atomic.AtomicInteger

/** What happened to the provisional message [oldMessageId]: Telegram confirmed it, or it failed. */
internal sealed class SendEvent {
    abstract val oldMessageId: Long

    class Succeeded(override val oldMessageId: Long, val message: TdApi.Message?) : SendEvent()
    class Failed(override val oldMessageId: Long, val error: TdError) : SendEvent()
    class Aborted(override val oldMessageId: Long, val error: TdError) : SendEvent()
}

/**
 * Send [content] to [channelId] and wait until Telegram confirms delivery.
 * Returns the final message (with its permanent id).
 *
 * - Updates are subscribed BEFORE the request is sent, so "send succeeded" can never be missed,
 *   even when it arrives before the sendMessage response.
 * - [onProgress] gets 0..100 for the uploaded file ([localSize] is used if TDLib doesn't know the size yet).
 * - Every value [abortSignal] emits aborts the send with [TD_ERROR_WIFI_LOST]; [abortErrors] allows
 *   specifying an exact [TdError] (e.g. charging lost vs Wi-Fi lost). If Telegram had already confirmed
 *   delivery right before the abort took effect, the confirmed message is returned instead of failing
 *   and leaving an untracked duplicate in the channel.
 * - If the caller is cancelled, the provisional message (and any already-confirmed permanent message
 *   buffered in [events]) is deleted so a retry never posts it a second time.
 *
 * [scope] hosts the update collector and the abort watcher; it must outlive this call.
 */
internal suspend fun TdTransport.sendAndAwaitDelivery(
    scope: CoroutineScope,
    channelId: Long,
    content: TdApi.InputMessageContent,
    localSize: Long,
    onProgress: ((Int) -> Unit)? = null,
    abortSignal: Flow<String>? = null,
    abortErrors: Flow<TdError>? = null,
): TdApi.Message {
    val transport = this
    val events = Channel<SendEvent>(Channel.UNLIMITED)
    val tdFileId = AtomicInteger(-1)
    val collector = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        transport.updates.collect { u ->
            when (u) {
                is TdApi.UpdateMessageSendSucceeded -> events.trySend(SendEvent.Succeeded(u.oldMessageId, u.message))
                is TdApi.UpdateMessageSendFailed -> events.trySend(
                    SendEvent.Failed(
                        u.oldMessageId,
                        TdError(u.error?.code ?: -1, u.error?.message ?: "Message send failed"),
                    ),
                )
                is TdApi.UpdateFile -> if (onProgress != null) {
                    val f = u.file ?: return@collect
                    if (f.id != tdFileId.get()) return@collect
                    val total = f.size.takeIf { it > 0 } ?: localSize
                    val done = f.remote?.uploadedSize ?: 0L
                    if (total > 0) onProgress((done * 100 / total).toInt().coerceIn(0, 100))
                }
                else -> Unit
            }
        }
    }
    var pendingTempId: Long? = null
    try {
        val sent = transport.sendRequest(
            TdApi.SendMessage().also {
                it.chatId = channelId
                it.inputMessageContent = content
            },
        )
        // This is a provisional message; its id is replaced once sent.
        val tempId = sent.id.takeIf { it != 0L }
            ?: throw TdError(-1, "sendMessage returned no message id")
        pendingTempId = tempId
        mainFileOf(sent.content)?.id?.let { tdFileId.set(it) }

        val combinedAborts: Flow<TdError>? = when {
            abortSignal != null && abortErrors != null -> merge(
                abortSignal.map { reason -> TdError(TD_ERROR_WIFI_LOST, reason) },
                abortErrors,
            )
            abortSignal != null -> abortSignal.map { reason -> TdError(TD_ERROR_WIFI_LOST, reason) }
            else -> abortErrors
        }

        val watcher = combinedAborts?.let { signal ->
            scope.launch {
                signal.collect { error ->
                    transport.deleteMessageQuietly(channelId, tempId)
                    events.trySend(SendEvent.Aborted(tempId, error))
                }
            }
        }
        return try { awaitSent(events, tempId) } finally { watcher?.cancel() }
    } catch (e: CancellationException) {
        pendingTempId?.let { id ->
            val deliveredId = drainDeliveredMessageId(events, id)
            withContext(NonCancellable) {
                if (deliveredId != null) {
                    transport.deleteMessageQuietly(channelId, deliveredId)
                } else {
                    transport.deleteMessageQuietly(channelId, id)
                }
            }
        }
        throw e
    } finally {
        collector.cancel()
        events.close()
    }
}

/** Drain any buffered Succeeded event for [tempId] and return its permanent message id if already delivered. */
private fun drainDeliveredMessageId(events: ReceiveChannel<SendEvent>, tempId: Long): Long? {
    var delivered: Long? = null
    while (true) {
        val next = events.tryReceive().getOrNull() ?: break
        if (next is SendEvent.Succeeded && next.oldMessageId == tempId && next.message != null && next.message.id != 0L) {
            delivered = next.message.id
        }
    }
    return delivered
}

/** Wait for the final message that replaces provisional message [tempId]. */
internal suspend fun awaitSent(
    events: ReceiveChannel<SendEvent>,
    tempId: Long,
): TdApi.Message {
    for (event in events) {
        if (event.oldMessageId != tempId) continue
        when (event) {
            is SendEvent.Failed -> throw event.error
            is SendEvent.Aborted -> {
                // If Telegram already confirmed delivery before our delete took effect, return it
                // rather than failing and leaving an untracked copy in the channel.
                while (true) {
                    val next = events.tryReceive().getOrNull() ?: break
                    if (next is SendEvent.Succeeded && next.oldMessageId == tempId && next.message != null) {
                        return next.message
                    }
                }
                throw event.error
            }
            is SendEvent.Succeeded -> return event.message
                ?: throw TdError(-1, "updateMessageSendSucceeded had no message")
        }
    }
    throw TdError(-1, "Upload cancelled before Telegram confirmed delivery")
}

private suspend fun TdTransport.deleteMessageQuietly(chatId: Long, messageId: Long) {
    try {
        sendRequest(
            TdApi.DeleteMessages().also {
                it.chatId = chatId
                it.messageIds = longArrayOf(messageId)
                it.revoke = true
            },
        )
    } catch (_: Exception) {
    }
}
