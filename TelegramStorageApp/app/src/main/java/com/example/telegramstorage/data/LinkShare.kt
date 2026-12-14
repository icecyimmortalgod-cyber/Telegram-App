package com.example.telegramstorage.data

import android.content.Context
import com.example.telegramstorage.api.TdError
import com.example.telegramstorage.api.TdTransport
import com.example.telegramstorage.api.sendRequest
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.drinkless.tdlib.TdApi

/** One temporary channel holding one shared file. [expiresAt] 0 = until removed; [link] empty = turned off. */
data class LinkShare(val chatId: Long, val createdAt: Long, val expiresAt: Long, val link: String, val name: String) {
    fun isExpired(now: Long) = expiresAt != 0L && now >= expiresAt
}

/**
 * Shares a file as an invite link to its own temporary private channel. The channel has protected content
 * (no saving or forwarding), the link admits one person, and deleting the channel removes the file for them too.
 */
@Singleton
class LinkShareManager @Inject constructor(
    private val transport: TdTransport,
    @ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences("link_share_v1", Context.MODE_PRIVATE)

    fun all(): List<LinkShare> = synchronized(LOCK) {
        prefs.all.values.mapNotNull { decode(it as? String) }.sortedByDescending { it.createdAt }
    }

    fun nextExpiry(): Long? = all().filter { it.expiresAt != 0L }.minOfOrNull { it.expiresAt }

    /** Returns the invite link. [minutes] 0 = no time limit. A half-made channel is deleted on failure. */
    suspend fun create(file: TelegramFile, minutes: Long): String {
        val chatId = transport.sendRequest(
            TdApi.CreateNewSupergroupChat().also {
                it.title = CHANNEL_TITLE
                it.isChannel = true
                it.description = ""
            },
        ).id
        val now = System.currentTimeMillis()
        val expiresAt = if (minutes == 0L) 0L else now + minutes * 60_000L
        // Recorded at once, so it can still be removed if the app dies half way.
        var share = LinkShare(chatId, now, expiresAt, "", file.fileName)
        save(share)
        try {
            // Protection goes on before the file goes in.
            transport.sendRequest(TdApi.ToggleChatHasProtectedContent(chatId, true))
            copyInto(chatId, file)
            val invite = transport.sendRequest(
                TdApi.CreateChatInviteLink().also {
                    it.chatId = chatId
                    it.name = ""
                    it.expirationDate = (expiresAt / 1000L).toInt()
                    it.memberLimit = 1
                },
            )
            share = share.copy(link = invite.inviteLink)
            save(share)
            return share.link
        } catch (e: Exception) {
            withContext(NonCancellable) { runCatching { delete(share) } }
            throw e
        }
    }

    /** Nobody new can join; someone who already joined keeps access until [delete]. */
    suspend fun turnOffLink(share: LinkShare) {
        ensureChat(share.chatId)
        transport.sendRequest(TdApi.RevokeChatInviteLink(share.chatId, share.link))
        save(share.copy(link = ""))
    }

    /** Deletes the channel for everyone. The record stays if Telegram did not confirm it. */
    suspend fun delete(share: LinkShare) {
        try {
            ensureChat(share.chatId)
            transport.sendRequest(TdApi.DeleteChat(share.chatId))
        } catch (e: TdError) {
            // Already removed from inside Telegram.
            if (e.message?.contains("CHANNEL_PRIVATE") != true) throw e
        }
        synchronized(LOCK) { prefs.edit().remove(share.chatId.toString()).commit() }
    }

    /** Deletes every share whose time is up; false if any is still there. */
    suspend fun deleteExpired(): Boolean {
        val now = System.currentTimeMillis()
        return all().filter { it.isExpired(now) }.map { runCatching { delete(it) }.isSuccess }.all { it }
    }

    private suspend fun ensureChat(chatId: Long) {
        try {
            transport.sendRequest(TdApi.GetChat(chatId))
        } catch (_: TdError) {
            try {
                transport.sendRequest(TdApi.LoadChats(TdApi.ChatListMain(), 200))
            } catch (e: TdError) {
                if (e.code != 404) throw e
            }
            transport.sendRequest(TdApi.GetChat(chatId))
        }
    }

    /** Copies the stored message (no re-upload, no "forwarded from") and waits until Telegram confirms it. */
    private suspend fun copyInto(target: Long, file: TelegramFile) = coroutineScope {
        ensureChat(file.channelId)
        val events = Channel<SendEvent>(Channel.UNLIMITED)
        // Subscribed before sending, so a quick confirmation is not missed.
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            transport.updates.collect { u ->
                when (u) {
                    is TdApi.UpdateMessageSendSucceeded -> events.trySend(SendEvent.Succeeded(u.oldMessageId, u.message))
                    is TdApi.UpdateMessageSendFailed -> events.trySend(
                        SendEvent.Failed(u.oldMessageId, TdError(u.error?.code ?: -1, u.error?.message ?: "Message send failed")),
                    )
                    else -> Unit
                }
            }
        }
        try {
            val sent = transport.sendRequest(
                TdApi.ForwardMessages().also {
                    it.chatId = target
                    it.fromChatId = file.channelId
                    it.messageIds = longArrayOf(file.messageId)
                    it.sendCopy = true
                    it.removeCaption = true
                },
            )
            val pendingId = sent.messages?.firstOrNull()?.id?.takeIf { it != 0L }
                ?: throw TdError(-1, "Telegram would not copy this file")
            withTimeout(CONFIRM_TIMEOUT_MS) {
                while (true) {
                    val event = events.receive()
                    if (event.oldMessageId != pendingId) continue
                    if (event is SendEvent.Failed) throw event.error
                    break
                }
            }
        } finally {
            collector.cancel()
        }
    }

    private fun save(share: LinkShare) {
        val name = share.name.replace('\t', ' ').replace('\n', ' ')
        synchronized(LOCK) {
            prefs.edit().putString(
                share.chatId.toString(),
                "${share.chatId}\t${share.createdAt}\t${share.expiresAt}\t${share.link}\t$name",
            ).commit()
        }
    }

    private fun decode(line: String?): LinkShare? {
        val p = line?.split('\t', limit = 5) ?: return null
        if (p.size != 5) return null
        return LinkShare(
            p[0].toLongOrNull() ?: return null,
            p[1].toLongOrNull() ?: return null,
            p[2].toLongOrNull() ?: return null,
            p[3],
            p[4],
        )
    }

    private companion object {
        val LOCK = Any()
        const val CHANNEL_TITLE = "Shared file"
        const val CONFIRM_TIMEOUT_MS = 60_000L
    }
}
