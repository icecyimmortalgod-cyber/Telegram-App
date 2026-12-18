package com.example.telegramstorage.data

import android.content.SharedPreferences
import android.util.Base64
import com.example.telegramstorage.api.TdTransport
import com.example.telegramstorage.api.sendRequest
import org.drinkless.tdlib.TdApi
import java.util.Date

/** The part of the file table the channel sync reads and writes (implemented over [TelegramFileDao]). */
internal interface SyncStore {
    suspend fun filesInChannelAfter(channelId: Long, afterMessageId: Long, limit: Int): List<TelegramFile>
    suspend fun deleteFiles(files: List<TelegramFile>)
    suspend fun setThumb(id: Long, thumbId: String?, mini: String?)
    suspend fun countInChannel(channelId: Long): Int
    suspend fun existingMessageIds(channelId: Long, ids: List<Long>): List<Long>

    /** Which of [hashes] (at most 100) already belong to a stored row. */
    suspend fun existingHashes(hashes: List<String>): List<String>
    suspend fun insertAll(files: List<TelegramFile>)
}

internal class DaoSyncStore(private val dao: TelegramFileDao) : SyncStore {
    override suspend fun filesInChannelAfter(channelId: Long, afterMessageId: Long, limit: Int) =
        dao.filesInChannelAfter(channelId, afterMessageId, limit)

    override suspend fun deleteFiles(files: List<TelegramFile>) = dao.deleteFiles(files)
    override suspend fun setThumb(id: Long, thumbId: String?, mini: String?) = dao.setThumb(id, thumbId, mini)
    override suspend fun countInChannel(channelId: Long) = dao.countInChannel(channelId)
    override suspend fun existingMessageIds(channelId: Long, ids: List<Long>) = dao.existingMessageIds(channelId, ids)
    override suspend fun existingHashes(hashes: List<String>) = dao.existingHashes(hashes)
    override suspend fun insertAll(files: List<TelegramFile>) = dao.insertAllIgnore(files)
}

/** Per-channel sync bookkeeping that survives restarts. */
internal interface SyncState {
    /** Newest channel message id that a finished import has seen; 0 = never synced. */
    fun newestSynced(channelId: Long): Long
    fun setNewestSynced(channelId: Long, messageId: Long)

    /** Where the rolling deletion check continues; 0 = start from the oldest file. */
    fun deletionCursor(channelId: Long): Long
    fun setDeletionCursor(channelId: Long, messageId: Long)
}

/** [SyncState] in SharedPreferences ("sync_state"). The key names are unchanged from before the extraction. */
internal class PrefsSyncState(private val prefs: SharedPreferences) : SyncState {
    override fun newestSynced(channelId: Long) = prefs.getLong(NEWEST_SYNCED + channelId, 0L)
    override fun setNewestSynced(channelId: Long, messageId: Long) {
        prefs.edit().putLong(NEWEST_SYNCED + channelId, messageId).apply()
    }

    override fun deletionCursor(channelId: Long) = prefs.getLong(DELETION_CURSOR + channelId, 0L)
    override fun setDeletionCursor(channelId: Long, messageId: Long) {
        prefs.edit().putLong(DELETION_CURSOR + channelId, messageId).apply()
    }

    private companion object {
        const val NEWEST_SYNCED = "newest_synced_"
        const val DELETION_CURSOR = "deletion_cursor_"
    }
}

/**
 * Keeps the local file table in step with a Telegram channel (see [TelegramRepository.refresh]):
 * [removeDeleted] drops rows whose message is gone, [importNew] adds messages that are not stored.
 * It only talks to [TdTransport], [SyncStore] and [SyncState], so it is unit tested without Room.
 */
internal class ChannelSync(
    private val transport: TdTransport,
    private val store: SyncStore,
    private val state: SyncState,
    private val deletionWindow: Int = DELETION_CHECK_WINDOW,
) {

    /**
     * Rolling deletion check: instead of re-checking every stored file on each pull-to-refresh
     * (10k files = ~100 requests), verify at most [deletionWindow] files per refresh,
     * continuing where the previous refresh stopped and wrapping around at the end. Every file
     * is re-verified within a few refreshes while each refresh stays cheap.
     * Returns how many rows were removed.
     */
    suspend fun removeDeleted(channelId: Long): Int {
        val after = state.deletionCursor(channelId)
        val window = store.filesInChannelAfter(channelId, after, deletionWindow)
        val gone = mutableListOf<TelegramFile>()
        for (chunk in window.chunked(100)) {
            val res = transport.sendRequest(
                TdApi.GetMessages(channelId, chunk.map { it.messageId }.toLongArray()),
            )
            val messages = res.messages ?: continue
            // getMessages answers null for each id that no longer exists. If the reply
            // doesn't line up with what we asked, delete nothing.
            if (messages.size != chunk.size) continue
            chunk.forEachIndexed { i, f ->
                val m: TdApi.Message? = messages[i]
                if (m == null) {
                    gone += f
                } else if (f.thumbFileId == null && f.miniThumb == null && f.isMedia) {
                    // Older uploads: pick up the preview Telegram generated for them.
                    val (tid, mini) = previewOf(m.content)
                    if (tid != null || mini != null) store.setThumb(f.id, tid, mini)
                }
            }
        }
        if (gone.isNotEmpty()) store.deleteFiles(gone)
        // Advance only after the whole window was processed; wrap to the start after the last file.
        val next = if (window.size < deletionWindow) 0L else window.last().messageId
        state.setDeletionCursor(channelId, next)
        return gone.size
    }

    /**
     * Incremental import: remembers the newest message id that was fully synced and, on later
     * refreshes, only walks the history back to that id. The first sync (or a sync that was
     * interrupted) walks the whole channel with no page cap. The watermark is saved only after
     * the walk finished, so an interrupted import is simply resumed on the next refresh.
     * Returns how many rows were added.
     */
    suspend fun importNew(
        channelId: Long,
        category: FileCategory,
        excludedMessageIds: Set<Long> = emptySet(),
    ): Int {
        // If the local table was wiped (destructive migration, reset) a stale watermark must not hide the channel.
        val watermark = if (store.countInChannel(channelId) == 0) 0L else state.newestSynced(channelId)
        var newest = 0L
        var added = 0
        var cursor = 0L
        var reachedKnown = false
        while (!reachedKnown) {
            val res = transport.sendRequest(
                TdApi.GetChatHistory().also {
                    it.chatId = channelId
                    it.fromMessageId = cursor
                    it.offset = 0
                    it.limit = 100
                    it.onlyLocal = false
                },
            )
            val messages = res.messages?.filterNotNull().orEmpty()
            if (messages.isEmpty()) break
            var oldest = Long.MAX_VALUE
            val fresh = mutableListOf<TdApi.Message>()
            for (m in messages) {
                oldest = minOf(oldest, m.id)
                newest = maxOf(newest, m.id)
                if (m.id <= watermark) reachedKnown = true else fresh += m
            }
            if (fresh.isNotEmpty()) {
                // Rows this device uploaded itself or hid in the recycle bin are skipped.
                val existing = store.existingMessageIds(channelId, fresh.map { it.id }).toHashSet()
                val rows = withUniqueHashes(
                    fresh.mapNotNull { m ->
                        if (m.id in existing || m.id in excludedMessageIds) null else messageToFile(m, channelId, category)
                    },
                )
                if (rows.isNotEmpty()) {
                    store.insertAll(rows)
                    added += rows.size
                }
            }
            // No message older than the cursor means we reached the start of the channel.
            if (oldest == Long.MAX_VALUE || (cursor != 0L && oldest >= cursor)) break
            cursor = oldest
        }
        if (newest > watermark) state.setNewestSynced(channelId, newest)
        return added
    }

    /**
     * The content hash is unique in the table, so only one row may own a given hash. If the same
     * file sits in the channel twice (uploaded from two phones before hashes were shared), or this
     * phone already stores that hash, the extra rows are imported without one. Without this a
     * unique-index clash would make the insert replace (delete) the row that already owns it.
     */
    private suspend fun withUniqueHashes(rows: List<TelegramFile>): List<TelegramFile> {
        val hashes = rows.mapNotNull { it.contentHash }
        if (hashes.isEmpty()) return rows
        val taken = store.existingHashes(hashes.distinct()).toHashSet()
        val seen = HashSet<String>()
        return rows.map { row ->
            val hash = row.contentHash
            if (hash != null && (hash in taken || !seen.add(hash))) row.copy(contentHash = null) else row
        }
    }

    companion object {
        /** Files re-verified against Telegram per refresh (3 requests of 100). */
        const val DELETION_CHECK_WINDOW = 300
    }
}

/** Turns a channel message (document, photo or video) into a local row; null for anything else. */
internal fun messageToFile(message: TdApi.Message, channelId: Long, category: FileCategory): TelegramFile? {
    val content = message.content ?: return null
    val rawCaption = when (content) {
        is TdApi.MessageDocument -> content.caption?.text
        is TdApi.MessageVideo -> content.caption?.text
        is TdApi.MessagePhoto -> content.caption?.text
        else -> return null
    }
    val main = mainFileOf(content) ?: return null
    val messageId = message.id
    // Photos and videos keep their original file name (line 1) and "Taken: <date>" in the caption.
    val lines = rawCaption.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
    // Vault ciphertext blobs and encrypted index backups are managed exclusively by VaultStore; never surface them in the regular library.
    // New-style Vault files have no caption and are recognised by their random `.dat` name instead.
    if (content is TdApi.MessageDocument && VaultDisguise.isVaultDocument(rawCaption, content.document?.fileName)) return null
    val takenAt = lines.firstNotNullOfOrNull { parseTaken(it) }
    val contentHash = lines.firstNotNullOfOrNull { parseHash(it) }
    val sourceTag = lines.firstNotNullOfOrNull { parseSource(it) }
    val caption = lines.firstOrNull()?.takeIf { parseTaken(it) == null && parseHash(it) == null && parseSource(it) == null }
    val (name, mime) = when (content) {
        is TdApi.MessageDocument ->
            (content.document?.fileName?.takeIf { it.isNotBlank() } ?: "file_$messageId") to
                content.document?.mimeType.orEmpty().ifBlank { "application/octet-stream" }
        is TdApi.MessageVideo ->
            (content.video?.fileName?.takeIf { it.isNotBlank() } ?: caption ?: "video_$messageId.mp4") to
                content.video?.mimeType.orEmpty().ifBlank { "video/mp4" }
        else -> (caption ?: "photo_$messageId.jpg") to "image/jpeg"
    }
    val (thumbId, mini) = previewOf(content)
    return TelegramFile(
        fileName = name,
        fileSize = main.size,
        mimeType = mime,
        category = category,
        channelId = channelId,
        messageId = messageId,
        fileId = main.remote?.id,
        uploadedAt = Date(message.date.toLong() * 1000L),
        status = FileStatus.UPLOADED,
        thumbFileId = thumbId,
        miniThumb = mini,
        takenAt = takenAt,
        contentHash = contentHash,
        sourceTag = sourceTag,
    )
}

/** (remote id of a small preview image, inline mini thumbnail) for any supported message content. */
internal fun previewOf(content: TdApi.MessageContent?): Pair<String?, String?> = when (content) {
    is TdApi.MessageDocument ->
        content.document.let { thumbRemoteId(it?.thumbnail) to miniThumbOf(it?.minithumbnail) }
    is TdApi.MessageVideo ->
        content.video.let { thumbRemoteId(it?.thumbnail) to miniThumbOf(it?.minithumbnail) }
    is TdApi.MessagePhoto -> {
        val sizes = photoSizes(content)
        // Smallest size that is still at least 800 px (sharp enough to read text in a grid cell), else the largest one.
        val pick = sizes.firstOrNull { maxOf(it.width, it.height) >= 800 } ?: sizes.lastOrNull()
        pick?.photo?.remote?.id to miniThumbOf(content.photo?.minithumbnail)
    }
    else -> null to null
}

/** Remote id of a preview image, if Telegram has one. */
private fun thumbRemoteId(thumb: TdApi.Thumbnail?): String? = thumb?.file?.remote?.id

/** The inline mini thumbnail as Base64 (NO_WRAP), the format stored in Room. */
private fun miniThumbOf(mini: TdApi.Minithumbnail?): String? =
    mini?.data?.let { Base64.encodeToString(it, Base64.NO_WRAP) }

/** Format of the "Taken: ..." caption line that carries the capture date through a re-sync. */
internal const val TAKEN_FORMAT = "yyyy-MM-dd HH:mm:ss Z"

/**
 * Caption line that carries the SHA-256 of the original bytes: "SHA-256: <64 hex digits>".
 * Written on upload and read back on import, so a phone that did not upload a file can still
 * recognise it by content (photos too: Telegram recompresses them, the caption keeps the hash
 * of the original). Files uploaded before this line existed have no hash.
 */
internal const val HASH_LINE_PREFIX = "SHA-256: "

/** Caption marker that older versions placed on encrypted Vault documents (no longer written; see VaultDisguise). */
internal const val VAULT_CAPTION_MARKER = "#tgs-vault"

/** Caption marker that older versions placed on encrypted Vault index backups (no longer written; see VaultDisguise). */
internal const val VAULT_BACKUP_CAPTION_MARKER = "#tgs-vault-backup-v1"

/** The lowercase hex hash in a "SHA-256: ..." caption line, or null if the line is anything else. */
internal fun parseHash(line: String): String? {
    if (!line.startsWith(HASH_LINE_PREFIX)) return null
    val hex = line.removePrefix(HASH_LINE_PREFIX).trim().lowercase()
    return hex.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
}

/** Caption line that says where the file came from on the phone: "Source: Camera". */
internal const val SOURCE_LINE_PREFIX = "Source: "

/** The tag in a "Source: ..." caption line, or null if the line is anything else. */
internal fun parseSource(line: String): String? {
    if (!line.startsWith(SOURCE_LINE_PREFIX)) return null
    return SourceTag.clean(line.removePrefix(SOURCE_LINE_PREFIX))
}

internal fun parseTaken(line: String): Date? {
    if (!line.startsWith("Taken: ")) return null
    return try {
        java.text.SimpleDateFormat(TAKEN_FORMAT, java.util.Locale.US).parse(line.removePrefix("Taken: ").trim())
    } catch (e: Exception) {
        null
    }
}
