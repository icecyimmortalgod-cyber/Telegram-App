package com.example.telegramstorage.data

import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import android.util.LruCache
import androidx.exifinterface.media.ExifInterface
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.room.withTransaction
import com.example.telegramstorage.BuildConfig
import com.example.telegramstorage.R
import com.example.telegramstorage.api.TD_ERROR_CHARGING_LOST
import com.example.telegramstorage.api.TD_ERROR_WIFI_LOST
import com.example.telegramstorage.api.TdError
import com.example.telegramstorage.api.TdTransport
import com.example.telegramstorage.api.sendRequest
import com.example.telegramstorage.net.NetworkPolicy
import com.example.telegramstorage.release.LibraryMetadataStore
import com.example.telegramstorage.release.RecycleBinStore
import com.example.telegramstorage.ui.UiText
import com.example.telegramstorage.ui.displayReason
import com.example.telegramstorage.vault.RemoteRef
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.drinkless.tdlib.TdApi
import java.io.File
import java.io.IOException
import java.security.DigestInputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Single source of truth: local Room metadata + TDLib remote operations.
 *
 * Uploads: sendMessage(inputFileLocal) → wait for updateMessageSendSucceeded
 *          → parse file_id/message_id → save to Room.
 * Downloads: downloadFile(file_id) → save to external files dir → open.
 */
@Singleton
class TelegramRepository @Inject constructor(
    private val database: AppDatabase,
    private val transport: TdTransport,
    @ApplicationContext private val context: Context,
    private val releaseMetadata: LibraryMetadataStore,
    private val recycleBin: RecycleBinStore,
    private val privateUploader: com.example.telegramstorage.upload.PrivateUploader,
    private val privateLabeler: com.example.telegramstorage.scan.PrivateLabeler,
) {

    private val dao = database.telegramFileDao()

    // ---- Reads -------------------------------------------------------------

    suspend fun findById(id: Long): TelegramFile? = dao.findById(id)

    /**
     * Like [findById], but also finds a file that is in the trash. Its Telegram message is kept for
     * 30 days, so the viewer can still show it (the Trash screen previews files before restore/delete).
     */
    suspend fun findByIdOrTrashed(id: Long): TelegramFile? =
        dao.findById(id) ?: withContext(Dispatchers.IO) { recycleBin.all().firstOrNull { it.file.id == id }?.file }

    suspend fun findByFileId(fileId: String): TelegramFile? = dao.findByFileId(fileId)

    suspend fun insert(file: TelegramFile): Long = dao.insert(file)

    fun filesByCategory(category: FileCategory): Flow<List<TelegramFile>> =
        dao.filesByCategory(category)

    fun allFiles(): Flow<List<TelegramFile>> = dao.allFiles()

    /** Photos in Telegram whose words have not been read yet, newest first (see PhotoTextWorker). */
    suspend fun photosWaitingForText(limit: Int): List<TelegramFile> =
        dao.nextForOcr(limit, com.example.telegramstorage.ocr.PhotoTextLogic.MAX_FILE_BYTES)

    suspend fun saveTextOfPhoto(id: Long, text: String) = dao.setOcrText(id, text)

    suspend fun countPhotosWaitingForText(): Int = dao.countWaitingForOcr()

    /**
     * The category list for [spec] (search, Dusty filter, sort), loaded page by page. [startOffset] starts
     * the list that many rows down (the timeline jump); the rows above it load when the user scrolls up.
     */
    fun pagedFiles(spec: ListSpec, startOffset: Int = 0): Flow<PagingData<TelegramFile>> {
        val (sql, args) = ListSql.list(spec)
        return Pager(PagingConfig(pageSize = 60, enablePlaceholders = false), initialKey = startOffset.takeIf { it > 0 }) {
            dao.pagingRaw(androidx.sqlite.db.SimpleSQLiteQuery(sql, args))
        }.flow
    }

    /** Files per month for the timeline rail, newest month first. */
    suspend fun monthBuckets(spec: ListSpec): List<MonthBucket> {
        val (sql, args) = ListSql.months(spec)
        return dao.monthBucketsRaw(androidx.sqlite.db.SimpleSQLiteQuery(sql, args))
    }

    /** Dusty files / bytes / everything stored, kept up to date, for the home card. [cutoff] = [DustPolicy.cutoffMillis]. */
    fun dustSummary(cutoff: Long): Flow<DustSummary> = dao.dustSummary(cutoff)

    /** The category that holds the most dusty bytes, or null when there is no dust. */
    suspend fun dustiestCategory(cutoff: Long): FileCategory? =
        dao.dustByCategory(cutoff).maxByOrNull { it.bytes }?.category

    /** Remember that the user opened [id] in the app (it stops being dusty). */
    suspend fun markOpened(id: Long) = dao.setLastOpened(id, System.currentTimeMillis())

    /** Mark [files] "keep forever" (never flagged as dusty), or clear that mark. */
    /** Files and bytes per source tag and category, kept up to date (the Sources screen). */
    fun sourceStats(): Flow<List<SourceStat>> = dao.observeSourceStats()

    /**
     * Gives [file] the source [tag] (null removes it). The local row changes first; then the Telegram caption is
     * updated so the tag also reaches other phones and survives a reinstall. If Telegram cannot be reached the
     * local tag still stands, and false is returned for the remote part.
     */
    suspend fun setSourceTag(file: TelegramFile, tag: String?): Boolean {
        val clean = SourceTag.clean(tag)
        dao.setSourceTag(listOf(file.id), clean)
        return try {
            ensureChat(file.channelId)
            val message = transport.sendRequest(TdApi.GetMessage(file.channelId, file.messageId))
            val old = when (val c = message.content) {
                is TdApi.MessageDocument -> c.caption?.text
                is TdApi.MessageVideo -> c.caption?.text
                is TdApi.MessagePhoto -> c.caption?.text
                else -> return false
            }
            val updated = SourceTag.captionWithSource(old, clean)
            if (updated != old.orEmpty()) {
                transport.sendRequest(TdApi.EditMessageCaption().also {
                    it.chatId = file.channelId
                    it.messageId = file.messageId
                    it.caption = formattedText(updated)
                })
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    /**
     * One-time pass for files uploaded before tags existed: tags each untagged file the file name clearly points to
     * (WhatsApp, Screenshots, Recordings, Snapchat, camera names). Local only, so it is fast and never hits Telegram's
     * rate limits; opening a file's Source row writes the tag to Telegram too. Returns how many files got a tag.
     */
    suspend fun tagExistingFromNames(): Int = withContext(Dispatchers.IO) {
        val byTag = HashMap<String, MutableList<Long>>()
        for (row in dao.untaggedNames()) {
            val tag = SourceTag.fromFileName(row.name) ?: continue
            byTag.getOrPut(tag) { ArrayList() } += row.id
        }
        var count = 0
        for ((tag, ids) in byTag) {
            ids.chunked(500).forEach { dao.setSourceTag(it, tag) }
            count += ids.size
        }
        count
    }

    suspend fun setKeepForever(files: List<TelegramFile>, keep: Boolean) {
        files.map { it.id }.chunked(500).forEach { dao.setKeepForever(it, keep) }
    }

    /** Paged list for the category screens: only the visible window is loaded from Room. */
    fun pagedFilesByCategory(category: FileCategory): Flow<PagingData<TelegramFile>> =
        Pager(PagingConfig(pageSize = 60, enablePlaceholders = false)) { dao.pagingByCategory(category) }.flow

    /** Same paging as [pagedFilesByCategory], limited to names containing [query] (case-insensitive). */
    fun pagedSearch(category: FileCategory, query: String): Flow<PagingData<TelegramFile>> {
        val escaped = escapeLike(query)
        return Pager(PagingConfig(pageSize = 60, enablePlaceholders = false)) {
            dao.searchPagingByCategory(category, escaped)
        }.flow
    }

    /** Home search: like [pagedSearch] but across every category. */
    fun pagedSearchAll(query: String): Flow<PagingData<TelegramFile>> {
        val escaped = escapeLike(query)
        return Pager(PagingConfig(pageSize = 60, enablePlaceholders = false)) {
            dao.searchPagingAll(escaped)
        }.flow
    }

    /** The [limit] newest files across all categories, kept up to date. */
    fun recentFiles(limit: Int): Flow<List<TelegramFile>> = dao.recent(limit)

    /** Calendar: the dates (epoch millis, [from] inclusive, [to] exclusive) of all files in a range, kept up to date. */
    fun displayTimesBetween(from: Long, to: Long): Flow<List<Long>> = dao.displayTimesBetween(from, to)

    /** Calendar: the files of a date range (one day), newest first, kept up to date. */
    fun filesBetween(from: Long, to: Long): Flow<List<TelegramFile>> = dao.filesBetween(from, to)

    /** [usageByCategory], kept up to date. */
    fun usageByCategoryFlow(): Flow<List<CategoryUsage>> = dao.usageByCategoryFlow()

    /**
     * Delete [file] from its Telegram channel (for everyone) and then from the local list.
     * If Telegram refuses (offline, no rights) a [TdError] is thrown and the row stays.
     * A copy already saved to Downloads is not touched.
     */
    suspend fun deleteFile(file: TelegramFile) = deleteFiles(listOf(file))

    /** Hide a file from the active library without deleting its Telegram message (30-day recycle bin). */
    suspend fun hideFromLibrary(file: TelegramFile) = withContext(Dispatchers.IO) { dao.delete(file) }

    // ---- Trash (30 days) ------------------------------------------------------

    /** Everything in the trash, newest first. */
    fun trashItems(): List<com.example.telegramstorage.release.RecycleBinItem> = recycleBin.all()

    /**
     * "Delete" for the user: the files leave the library but their Telegram messages are kept, so they
     * can be restored for 30 days. The trash entry is written first and undone if hiding fails, so a
     * file is never in neither place. Tags and albums are kept for a restore.
     */
    suspend fun moveToTrash(files: List<TelegramFile>) = withContext(Dispatchers.IO) {
        if (files.isEmpty()) return@withContext
        files.forEach { recycleBin.put(it) }
        try {
            dao.deleteFiles(files)
        } catch (e: Exception) {
            files.forEach { recycleBin.remove(it.id) }
            throw e
        }
    }

    /** Puts trashed files back in the library (their Telegram messages were never touched). */
    suspend fun restoreFromTrash(items: List<com.example.telegramstorage.release.RecycleBinItem>) = withContext(Dispatchers.IO) {
        items.forEach {
            dao.insert(it.file)
            recycleBin.remove(it.file.id)
        }
    }

    /** The "Undo" of [moveToTrash]: puts exactly those files straight back in the library. */
    suspend fun undoTrash(files: List<TelegramFile>) = withContext(Dispatchers.IO) {
        val ids = files.map { it.id }.toSet()
        recycleBin.all().filter { it.file.id in ids }.forEach {
            dao.insert(it.file)
            recycleBin.remove(it.file.id)
        }
    }

    /** Deletes trashed files from Telegram for good, then drops them from the trash. Throws if Telegram did not delete. */
    suspend fun deleteTrashedForever(items: List<com.example.telegramstorage.release.RecycleBinItem>) {
        if (items.isEmpty()) return
        deleteFiles(items.map { it.file })
        withContext(Dispatchers.IO) { items.forEach { recycleBin.remove(it.file.id) } }
    }

    /** Deletes trashed files whose 30 days are up. Returns how many were removed; failures are left for next time. */
    suspend fun purgeExpiredTrash(): Int {
        val expired = recycleBin.expired()
        if (expired.isEmpty()) return 0
        return try {
            deleteTrashedForever(expired)
            expired.size
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            0
        }
    }

    /** Restore a previously trashed metadata row. The remote message was intentionally retained. */
    suspend fun restoreFromRecycleBin(file: TelegramFile): Long = withContext(Dispatchers.IO) { dao.insert(file) }

    /** Outcome of verifying a stored file's remote bytes against its saved upload hash. */
    enum class VerificationResult { VERIFIED, MISMATCH, NOT_VERIFIABLE }

    /**
     * Always re-download [file] from Telegram (never reading a local Downloads copy or content:// URI)
     * and return the lowercase SHA-256 hex of the remote bytes.
     */
    suspend fun computeRemoteHash(file: TelegramFile): String = withContext(Dispatchers.IO) {
        val tdFileId = resolveTdFileId(file)
        withTdFileRef(tdFileId) {
            val result = transport.downloadAndAwait(tdFileId, file.fileSize)
            val path = result.local?.path
            if (result.local?.isDownloadingCompleted != true || path.isNullOrEmpty()) {
                throw TdError(
                    -1,
                    "Download did not complete for ${file.fileName}",
                    UiText.of(R.string.error_download_incomplete, file.fileName),
                )
            }
            val digest = MessageDigest.getInstance("SHA-256")
            File(path).inputStream().buffered().use { input ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                try {
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        digest.update(buffer, 0, n)
                    }
                } finally {
                    buffer.fill(0)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }
    }

    /**
     * Verify [file]'s remote bytes against the SHA-256 recorded at upload time.
     * Distinguishes unverifiable items (no hash or photo recompressed by Telegram as MessagePhoto)
     * from genuine byte mismatches.
     */
    suspend fun verifyRemoteFileResult(file: TelegramFile): VerificationResult {
        val expected = file.contentHash?.takeIf { it.isNotBlank() } ?: return VerificationResult.NOT_VERIFIABLE
        ensureChat(file.channelId)
        val message = transport.sendRequest(TdApi.GetMessage(file.channelId, file.messageId))
        // Photos uploaded as Telegram media (MessagePhoto) are recompressed server-side, so the
        // original-byte hash cannot match regardless of what the current UploadFormat setting is.
        if (message.content is TdApi.MessagePhoto) return VerificationResult.NOT_VERIFIABLE
        val actual = computeRemoteHash(file)
        return if (actual.equals(expected, ignoreCase = true)) VerificationResult.VERIFIED else VerificationResult.MISMATCH
    }

    suspend fun verifyRemoteFile(file: TelegramFile): Boolean =
        verifyRemoteFileResult(file) == VerificationResult.VERIFIED

    /**
     * Delete several files at once (one Telegram request per 100 messages of a channel). Rows are
     * removed locally batch by batch, so if a later batch fails (offline, no rights) the [TdError]
     * is thrown and the files not yet deleted stay in the list.
     */
    suspend fun deleteFiles(files: List<TelegramFile>) {
        for ((channelId, group) in files.groupBy { it.channelId }) {
            ensureChat(channelId)
            for (chunk in group.chunked(100)) {
                deleteMessagesAndVerify(
                    channelId = channelId,
                    ids = chunk.map { it.messageId }.toLongArray(),
                    failureMessage = "Telegram did not delete the message(s)",
                    failureUiText = UiText.of(R.string.error_delete_not_applied),
                )
                dao.deleteFiles(chunk)
                chunk.forEach { releaseMetadata.clear(it.id) }
            }
        }
    }

    /**
     * Ask Telegram to delete [ids] in [channelId] and confirm they are gone via `GetMessages`.
     * Network/permission [TdError]s from verification are propagated (never treated as "0 remaining"),
     * so an offline or refused delete can never drop local rows while remote messages stay behind.
     */
    private suspend fun deleteMessagesAndVerify(
        channelId: Long,
        ids: LongArray,
        failureMessage: String,
        failureUiText: UiText? = null,
    ) {
        if (ids.isEmpty()) return
        transport.sendRequest(
            TdApi.DeleteMessages().also {
                it.chatId = channelId
                it.messageIds = ids
                it.revoke = true
            },
        )
        repeat(DELETE_VERIFY_ATTEMPTS) {
            if (messagesStillThere(channelId, ids) == 0) return
            delay(DELETE_VERIFY_DELAY_MS)
        }
        throw TdError(-1, failureMessage, failureUiText)
    }

    /** How many of [ids] Telegram still lists in [channelId]; rethrows [TdError] on failure. */
    private suspend fun messagesStillThere(channelId: Long, ids: LongArray): Int =
        transport.sendRequest(TdApi.GetMessages(channelId, ids)).messages?.count { it != null } ?: 0

    // ---- Move between categories -------------------------------------------

    /**
     * Move [files] into the channel of [target]. Telegram cannot move a message between channels, so
     * each one is copied there (forwarded without the "Forwarded from" header, caption kept so the
     * name, taken date and content hash survive), the copy is awaited, and only then are the
     * originals deleted from their channel and the rows replaced. If anything fails before the
     * originals are deleted they stay where they were. Returns how many files were moved.
     */
    suspend fun moveFiles(files: List<TelegramFile>, target: FileCategory): Int {
        val targetChannel = getOrCreateChannelId(target)
        ensureChat(targetChannel)
        var moved = 0
        val others = files.filter { it.channelId != targetChannel }
        for ((sourceChannel, group) in others.groupBy { it.channelId }) {
            ensureChat(sourceChannel)
            for (chunk in group.chunked(100)) {
                moved += moveChunk(chunk, sourceChannel, targetChannel, target)
            }
        }
        return moved
    }

    private suspend fun moveChunk(
        chunk: List<TelegramFile>,
        sourceChannel: Long,
        targetChannel: Long,
        target: FileCategory,
    ): Int {
        // Subscribe BEFORE forwarding so a "send succeeded" that beats the response is not missed.
        val events = Channel<SendEvent>(Channel.UNLIMITED)
        val collector = uploadScope.launch(start = CoroutineStart.UNDISPATCHED) {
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
        val pending = HashMap<Long, Int>()
        val confirmed = HashMap<Int, TdApi.Message>()
        var committed = false
        try {
            val forwarded = transport.sendRequest(
                TdApi.ForwardMessages().also {
                    it.chatId = targetChannel
                    it.fromChatId = sourceChannel
                    it.messageIds = chunk.map { f -> f.messageId }.toLongArray()
                    it.sendCopy = true
                    it.removeCaption = false
                },
            )
            // forwarded.messages lines up with chunk; an entry is null when Telegram refused that one.
            forwarded.messages?.forEachIndexed { i, m -> if (m != null && m.id != 0L) pending[m.id] = i }
            val finished = withTimeoutOrNull(MOVE_CONFIRM_TIMEOUT_MS) {
                while (pending.isNotEmpty()) {
                    val event = events.receive()
                    val index = pending.remove(event.oldMessageId) ?: continue
                    when (event) {
                        is SendEvent.Failed -> throw event.error
                        is SendEvent.Aborted -> throw event.error
                        is SendEvent.Succeeded -> event.message?.let { confirmed[index] = it }
                    }
                }
                true
            }
            if (finished == null) {
                throw TdError(-1, "Telegram did not confirm the move in time", UiText.of(R.string.move_not_confirmed))
            }

            val oldFiles = ArrayList<TelegramFile>()
            val newFiles = ArrayList<TelegramFile>()
            for ((index, message) in confirmed) {
                val old = chunk.getOrNull(index) ?: continue
                val copy = messageToFile(message, targetChannel, target) ?: continue
                oldFiles += old
                newFiles += copy.copy(
                    uploadedAt = old.uploadedAt,
                    takenAt = copy.takenAt ?: old.takenAt,
                    sourceTag = copy.sourceTag ?: old.sourceTag,
                    contentHash = copy.contentHash ?: old.contentHash,
                    localPath = old.localPath,
                    status = if (old.localPath != null) FileStatus.DOWNLOADED else FileStatus.UPLOADED,
                    lastOpenedAt = old.lastOpenedAt,
                    keepForever = old.keepForever,
                )
            }
            if (oldFiles.size != chunk.size) {
                throw TdError(-1, "Telegram could not move all selected files", UiText.of(R.string.move_not_confirmed))
            }
            deleteMessagesAndVerify(
                channelId = sourceChannel,
                ids = oldFiles.map { f -> f.messageId }.toLongArray(),
                failureMessage = "Telegram did not delete the moved source message(s)",
                failureUiText = UiText.of(R.string.error_delete_not_applied),
            )
            // Replace atomically in one transaction so a crash or error never loses rows.
            database.withTransaction {
                dao.deleteFiles(oldFiles)
                dao.insertAll(newFiles)
            }
            oldFiles.forEach { releaseMetadata.clear(it.id) }
            committed = true
            return oldFiles.size
        } catch (e: Throwable) {
            if (!committed) {
                val orphanIds = (confirmed.values.map { it.id } + pending.keys).filter { it != 0L }.distinct().toLongArray()
                if (orphanIds.isNotEmpty()) {
                    withContext(NonCancellable) {
                        deleteMessageIdsQuietly(targetChannel, orphanIds)
                    }
                }
            }
            throw e
        } finally {
            collector.cancel()
            events.close()
        }
    }

    // ---- Use an existing channel for a category -----------------------------

    /** A channel of this account that could hold a category (see [listChannels]). */
    data class ChannelChoice(val chatId: Long, val title: String)

    /** Broadcast channels in the account's chat list, for the "choose existing channel" picker. */
    suspend fun listChannels(): List<ChannelChoice> {
        // LoadChats only loads one batch per call, so keep calling until Telegram answers 404
        // ("everything loaded"). Archived chats live in a separate list and are included too,
        // otherwise channels that are archived (or far down the chat list) never appear.
        val ids = LinkedHashSet<Long>()
        for (list in arrayOf<TdApi.ChatList>(TdApi.ChatListMain(), TdApi.ChatListArchive())) {
            for (page in 0 until MAX_CHAT_LIST_PAGES) {
                try {
                    transport.sendRequest(TdApi.LoadChats(list, CHAT_LIST_PAGE_SIZE))
                } catch (e: TdError) {
                    if (e.code == 404) break // every chat of this list is loaded
                    if (list is TdApi.ChatListArchive) break // archive problems must not hide main channels
                    throw e
                }
            }
            val chats = try {
                transport.sendRequest(TdApi.GetChats(list, MAX_LISTED_CHATS))
            } catch (e: TdError) {
                if (list is TdApi.ChatListArchive) continue else throw e
            }
            chats.chatIds?.forEach { ids += it }
        }
        val out = ArrayList<ChannelChoice>()
        for (id in ids) {
            val chat = try {
                transport.sendRequest(TdApi.GetChat(id))
            } catch (e: TdError) {
                continue
            }
            val type = chat.type as? TdApi.ChatTypeSupergroup ?: continue
            if (type.isChannel) out += ChannelChoice(id, chat.title?.takeIf { it.isNotBlank() } ?: id.toString())
        }
        return out
    }

    /**
     * Store [chatId] as the channel of [category] (the account must be an administrator there, or
     * uploads would fail later). Rejects a channel already assigned to another category so two
     * categories never fight over the same channel. The rows listed for the category's previous
     * channel are dropped from the local list only; those files stay in Telegram.
     */
    suspend fun useExistingChannel(category: FileCategory, chatId: Long) {
        ensureChat(chatId)
        if (!isAdmin(chatId)) {
            throw TdError(-1, "You are not an administrator of that channel", UiText.of(R.string.channel_not_admin))
        }
        val previous = channelMutex.withLock {
            val conflict = FileCategory.values().firstOrNull { it != category && loadChannelId(it) == chatId }
            if (conflict != null) {
                throw TdError(
                    -1,
                    "That channel is already used by ${conflict.name.lowercase()}",
                    UiText.of(R.string.channel_not_admin),
                )
            }
            if (loadVaultChannelId() == chatId) {
                throw TdError(
                    -1,
                    "That channel is reserved for the encrypted Vault",
                    UiText.of(R.string.channel_not_admin),
                )
            }
            if (loadPrivateChannelId() == chatId) {
                throw TdError(
                    -1,
                    "That channel is reserved",
                    UiText.of(R.string.channel_not_admin),
                )
            }
            val old = loadChannelId(category)
            prefs.edit().putLong(category.name, chatId).apply()
            old
        }
        if (previous != null && previous != chatId) {
            val dropped = dao.filesInChannel(previous).filter { it.category == category }
            if (dropped.isNotEmpty()) {
                dao.deleteFiles(dropped)
                dropped.forEach { releaseMetadata.clear(it.id) }
            }
        }
    }

    // ---- In-app viewer -------------------------------------------------------

    /**
     * Download [file] into TDLib's own cache (no copy in Downloads) and return where it is, for the
     * in-app viewer. TDLib manages that cache; "Clear preview cache" empties it.
     */
    suspend fun fetchForViewing(file: TelegramFile, onProgress: ((Int) -> Unit)? = null): String {
        file.localPath?.takeIf { isAvailable(it) }?.let { return it } // already saved to Downloads
        // Try each way of finding the file in turn: a download TDLib refuses ("Can't download or
        // generate the file") with one id may still work with the other.
        val candidates = resolveTdFileCandidates(file)
        for (tdFileId in candidates.dropLast(1)) {
            try {
                return downloadForViewing(file, tdFileId, onProgress)
            } catch (_: TdError) {
                // try the next id
            }
        }
        return downloadForViewing(file, candidates.last(), onProgress)
    }

    private suspend fun downloadForViewing(file: TelegramFile, tdFileId: Int, onProgress: ((Int) -> Unit)?): String =
        withTdFileRef(tdFileId) {
            val result = transport.downloadAndAwait(tdFileId, file.fileSize, onProgress)
            val path = result.local?.path
            if (result.local?.isDownloadingCompleted != true || path.isNullOrEmpty()) {
                throw TdError(-1, "Download did not complete for ${file.fileName}", UiText.of(R.string.error_download_incomplete, file.fileName))
            }
            path
        }

    // ---- Viewer copy: auto-delete 60 seconds after the viewer closes ---------------------

    private val viewedPrefs by lazy { context.getSharedPreferences(VIEWED_PREFS, Context.MODE_PRIVATE) }
    private val discardJobs = ConcurrentHashMap<Long, Job>()
    private val discardScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    /**
     * The viewer opened [fileId]: cancel any pending delete and remember the id, so the copy is
     * still removed at the next app start if the app is killed before the timer ends.
     */
    fun markViewed(fileId: Long) {
        discardJobs.remove(fileId)?.cancel()
        updateViewed { it.add(fileId.toString()) }
    }

    /**
     * The viewer closed: delete the downloaded copy after [delayMs] unless the same file is opened
     * again first. Local copy only. This never deletes the Telegram message.
     */
    fun scheduleViewedCopyDiscard(fileId: Long, delayMs: Long = VIEWED_COPY_KEEP_MS) {
        discardJobs.remove(fileId)?.cancel()
        val job = discardScope.launch {
            delay(delayMs)
            val file = findByIdOrTrashed(fileId)
            if (file == null || discardViewedCopy(file)) updateViewed { it.remove(fileId.toString()) }
            coroutineContext[Job]?.let { discardJobs.remove(fileId, it) }
        }
        discardJobs[fileId] = job
    }

    /** At app start (after sign-in): removes copies whose timer never finished. Retries ones that failed offline. */
    suspend fun sweepViewedCopies() {
        val ids = viewedPrefs.getStringSet(VIEWED_KEY, emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }
        for (id in ids) {
            if (discardJobs.containsKey(id)) continue
            val file = findByIdOrTrashed(id)
            if (file == null || discardViewedCopy(file)) updateViewed { it.remove(id.toString()) }
        }
    }

    private fun updateViewed(change: (MutableSet<String>) -> Unit) = synchronized(viewedPrefs) {
        val set = viewedPrefs.getStringSet(VIEWED_KEY, emptySet()).orEmpty().toMutableSet()
        change(set)
        viewedPrefs.edit().putStringSet(VIEWED_KEY, set).apply()
    }

    /**
     * Deletes TDLib's local copy of [file]. Calls only TDLib's DeleteFile (local cache), never
     * DeleteMessages. Skips a file that is being downloaded or streamed right now, and any path
     * outside the app's own files folder. A copy saved to Downloads is not touched.
     * Returns false if something could not be deleted yet (for example offline), so it is retried.
     */
    private suspend fun discardViewedCopy(file: TelegramFile): Boolean {
        val root = try {
            context.filesDir.canonicalPath + File.separator
        } catch (_: Exception) {
            return false
        }
        val ids = try {
            resolveTdFileCandidates(file)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
        var allDone = true
        for (id in ids) {
            if ((activeTdFileUsers[id]?.get() ?: 0) > 0) {
                allDone = false
                continue
            }
            try {
                val path = transport.sendRequest(TdApi.GetFile(id)).local?.path
                if (path.isNullOrEmpty() || !File(path).canonicalPath.startsWith(root)) continue
                transport.sendRequest(TdApi.DeleteFile(id))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                allDone = false
            }
        }
        return allDone
    }

    /**
     * Upload an already-encrypted Vault payload EXCLUSIVELY as a TDLib `InputMessageDocument`
     * (`disableContentTypeDetection = true`, `thumbnail = null`, random `.dat` name, no caption)
     * in the dedicated private Vault channel. NEVER uses `InputMessagePhoto` (which Telegram would
     * attempt to parse/recompress as JPEG/PNG and reject), and never places original filenames,
     * MIME types, or thumbnails in the Telegram message caption.
     */
    /**
     * Throws a clear, translated [TdError] when the "Wi-Fi only" or "Only while charging" setting
     * forbids uploading right now. Without this check, sending would start and then be cancelled
     * immediately by the abort watcher in [sendAndWait], with no useful reason shown.
     */
    fun requireUploadAllowed() {
        if (!NetworkPolicy.canUpload(context)) {
            val charging = com.example.telegramstorage.release.UploadPolicy.chargingOnly(context) &&
                !com.example.telegramstorage.release.UploadPolicy.isCharging(context)
            val code = if (charging) TD_ERROR_CHARGING_LOST else TD_ERROR_WIFI_LOST
            val message = if (charging) CHARGING_REQUIRED_MESSAGE else WIFI_REQUIRED_MESSAGE
            val text = if (charging) R.string.upload_charging_required else R.string.upload_wifi_required
            throw TdError(code, message, UiText.of(text))
        }
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun uploadVaultCiphertext(ciphertext: File, category: FileCategory): RemoteRef {
        requireUploadAllowed()
        require(ciphertext.isFile && ciphertext.length() > 0L) { "Encrypted Vault file is missing" }
        require(isVaultRemoteName(ciphertext.name)) {
            "Encrypted Vault upload must use an opaque randomized filename"
        }
        val channelId = getOrCreateVaultChannelId()
        ensureChat(channelId)
        val content = TdApi.InputMessageDocument().also {
            it.document = TdApi.InputFileLocal(ciphertext.absolutePath)
            it.disableContentTypeDetection = true
            it.thumbnail = null
            // No caption: a visible label would advertise that this is a hidden Vault file.
            // Regular sync recognises Vault files by their name shape instead (see VaultDisguise).
            it.caption = null
        }
        val sent = sendAndWait(channelId, content, ciphertext.length(), null)
        if (mainFileOf(sent.content) == null) throw TdError(-1, "Telegram did not return the encrypted document")
        scheduleVaultDisguise(channelId)
        return RemoteRef(channelId, sent.id)
    }

    /** New `.dat` names, plus the `<uuid>.enc` / 24-character names used by earlier versions. */
    private fun isVaultRemoteName(name: String): Boolean =
        VaultDisguise.isBlobName(name) || VAULT_REMOTE_NAME_REGEX.matches(name)

    /**
     * Runs [disguiseVaultChannel] once in the background: renames an old "TG Storage - Vault"
     * channel, clears its description, and removes the `#tgs-vault` caption from old uploads.
     * Failures are ignored and retried next time; nothing here is needed to read Vault files.
     */
    private fun scheduleVaultDisguise(channelId: Long, removeLegacyBackups: Boolean = false) {
        if (!removeLegacyBackups && prefs.getBoolean(VAULT_DISGUISE_DONE_KEY, false)) return
        uploadScope.launch {
            vaultDisguiseMutex.withLock {
                runCatching { disguiseVaultChannel(channelId, removeLegacyBackups) }
                    .onFailure { Log.w(TAG_VAULT_DISGUISE, "Vault channel clean-up will retry later", it) }
            }
        }
    }

    private suspend fun disguiseVaultChannel(channelId: Long, removeLegacyBackups: Boolean) {
        val alreadyDone = prefs.getBoolean(VAULT_DISGUISE_DONE_KEY, false)
        ensureChat(channelId)
        if (!alreadyDone) {
            val chat = transport.sendRequest(TdApi.GetChat(channelId))
            if (chat.title != VaultDisguise.CHANNEL_TITLE) {
                transport.sendRequest(TdApi.SetChatTitle().also {
                    it.chatId = channelId
                    it.title = VaultDisguise.CHANNEL_TITLE
                })
            }
            transport.sendRequest(TdApi.SetChatDescription().also {
                it.chatId = channelId
                it.description = VaultDisguise.CHANNEL_DESCRIPTION
            })
        }
        var cursor = 0L
        val legacyBackups = ArrayList<Long>()
        for (page in 0 until VAULT_DISGUISE_MAX_PAGES) {
            val history = transport.sendRequest(
                TdApi.GetChatHistory().also {
                    it.chatId = channelId
                    it.fromMessageId = cursor
                    it.offset = 0
                    it.limit = 100
                    it.onlyLocal = false
                },
            )
            val messages = history.messages?.filterNotNull().orEmpty()
            if (messages.isEmpty()) break
            var oldest = Long.MAX_VALUE
            for (m in messages) {
                oldest = minOf(oldest, m.id)
                val doc = m.content as? TdApi.MessageDocument ?: continue
                val caption = doc.caption?.text
                if (!alreadyDone && VaultDisguise.needsCaptionCleanup(caption)) {
                    transport.sendRequest(TdApi.EditMessageCaption().also {
                        it.chatId = channelId
                        it.messageId = m.id
                        it.caption = TdApi.FormattedText("", emptyArray())
                    })
                } else if (removeLegacyBackups && VaultDisguise.isLegacyBackup(caption)) {
                    legacyBackups += m.id
                }
            }
            if (oldest == Long.MAX_VALUE || (cursor != 0L && oldest >= cursor)) break
            cursor = oldest
        }
        if (legacyBackups.isNotEmpty()) {
            // Only reached right after a new-style backup was uploaded, so restore never loses its source.
            deleteMessagesAndVerify(
                channelId = channelId,
                ids = legacyBackups.toLongArray(),
                failureMessage = "Telegram did not delete the old Vault backups",
            )
        }
        prefs.edit().putBoolean(VAULT_DISGUISE_DONE_KEY, true).apply()
    }

    /**
     * Upload an encrypted Vault recovery bundle (wrapped key header + authenticated sealed index)
     * to the dedicated private Vault channel so the encrypted index survives app reinstall.
     */
    suspend fun uploadVaultBackupBundle(bundleBytes: ByteArray): RemoteRef = withContext(Dispatchers.IO) {
        require(bundleBytes.isNotEmpty() && bundleBytes.size.toLong() <= VAULT_BACKUP_MAX_BYTES) {
            "Encrypted Vault backup size is out of range"
        }
        val dir = File(context.cacheDir, VAULT_BACKUP_UPLOAD_DIR).apply {
            if (!exists() && !mkdirs()) throw IOException("Cannot create Vault backup upload cache")
        }
        val temp = File(dir, VaultDisguise.newBackupName())
        try {
            temp.outputStream().buffered().use { it.write(bundleBytes) }
            val channelId = getOrCreateVaultChannelId()
            ensureChat(channelId)
            val content = TdApi.InputMessageDocument().also {
                it.document = TdApi.InputFileLocal(temp.absolutePath)
                it.disableContentTypeDetection = true
                it.thumbnail = null
                // No caption; restore finds backups by their 20-character `.dat` name (see VaultDisguise).
                it.caption = null
            }
            val sent = sendAndWait(channelId, content, temp.length(), null)
            if (mainFileOf(sent.content) == null) throw TdError(-1, "Telegram did not return the Vault backup document")
            // A new-style backup now exists, so old captioned backups can go.
            scheduleVaultDisguise(channelId, removeLegacyBackups = true)
            RemoteRef(channelId, sent.id)
        } finally {
            temp.delete()
            if (dir.listFiles()?.isEmpty() == true) dir.delete()
        }
    }

    /**
     * Locate and download the newest encrypted Vault backup bundle from the dedicated private
     * Vault channel, or null if no backup exists yet.
     */
    suspend fun downloadLatestVaultBackupBundle(): ByteArray? = withContext(Dispatchers.IO) {
        val channelId = channelMutex.withLock {
            loadVaultChannelId() ?: findExistingVaultChannelId()?.also { found ->
                prefs.edit().putLong(VAULT_CHANNEL_KEY, found).apply()
            }
        } ?: return@withContext null
        ensureChat(channelId)
        var cursor = 0L
        var targetFile: TdApi.File? = null
        repeat(5) {
            if (targetFile != null) return@repeat
            val history = transport.sendRequest(
                TdApi.GetChatHistory().also {
                    it.chatId = channelId
                    it.fromMessageId = cursor
                    it.offset = 0
                    it.limit = 100
                    it.onlyLocal = false
                },
            )
            val messages = history.messages?.filterNotNull().orEmpty()
            if (messages.isEmpty()) return@repeat
            var oldest = Long.MAX_VALUE
            for (m in messages) {
                oldest = minOf(oldest, m.id)
                val doc = m.content as? TdApi.MessageDocument ?: continue
                if (VaultDisguise.isBackupMessage(doc.caption?.text, doc.document?.fileName)) {
                    targetFile = doc.document?.document
                    if (targetFile != null) break
                }
            }
            if (oldest == Long.MAX_VALUE || (cursor != 0L && oldest >= cursor)) return@repeat
            cursor = oldest
        }
        val tdFile = targetFile ?: return@withContext null
        withTdFileRef(tdFile.id) {
            val downloaded = transport.downloadAndAwait(tdFile.id, tdFile.size)
            val localPath = downloaded.local?.path
                ?.takeIf { downloaded.local?.isDownloadingCompleted == true && it.isNotBlank() }
                ?: throw TdError(-1, "Vault backup download did not complete")
            try {
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                var total = 0L
                try {
                    File(localPath).inputStream().use { input ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            require(total <= VAULT_BACKUP_MAX_BYTES) { "Vault backup exceeds size limit" }
                            out.write(buf, 0, n)
                        }
                    }
                } finally {
                    buf.fill(0)
                }
                out.toByteArray()
            } finally {
                deleteTdFileIfUnused(tdFile.id)
            }
        }
    }

    /** Download the encrypted document for a Vault entry into app cache (ciphertext only). */
    suspend fun downloadVaultCiphertext(remote: RemoteRef, remoteName: String): File = withContext(Dispatchers.IO) {
        ensureChat(remote.chatId)
        scheduleVaultDisguise(remote.chatId)
        val message = transport.sendRequest(TdApi.GetMessage(remote.chatId, remote.messageId))
        val tdFile = mainFileOf(message.content)
            ?: throw TdError(-1, "The encrypted Vault document is missing from Telegram")
        withTdFileRef(tdFile.id) {
            val downloaded = transport.downloadAndAwait(tdFile.id, tdFile.size)
            val localPath = downloaded.local?.path
                ?.takeIf { downloaded.local?.isDownloadingCompleted == true && it.isNotBlank() }
                ?: throw TdError(-1, "The encrypted Vault download did not complete")
            val dir = File(context.cacheDir, VAULT_CIPHERTEXT_DOWNLOAD_DIR).apply {
                if (!exists() && !mkdirs()) throw IOException("Cannot create encrypted download cache")
            }
            val safeName = remoteName.takeIf { isVaultRemoteName(it) } ?: VaultDisguise.newBlobName()
            val copy = File(dir, "${UUID.randomUUID()}_$safeName")
            try {
                File(localPath).inputStream().use { input ->
                    copy.outputStream().buffered().use { output -> copyWithCancellation(input, output) }
                }
            } catch (failure: Throwable) {
                copy.delete()
                throw failure
            } finally {
                deleteTdFileIfUnused(tdFile.id)
            }
            copy
        }
    }

    /** Delete the Telegram message backing a Vault entry and verify it disappeared. */
    suspend fun deleteVaultCiphertext(remote: RemoteRef) {
        ensureChat(remote.chatId)
        deleteMessagesAndVerify(
            channelId = remote.chatId,
            ids = longArrayOf(remote.messageId),
            failureMessage = "Telegram did not delete the encrypted Vault document",
        )
    }

    /** Send a signed remote-lock command to this account's Saved Messages. */
    suspend fun sendRemoteLockCommand(command: String) {
        require(command.startsWith("/vault-lock:"))
        val me = transport.sendRequest(TdApi.GetMe())
        val content = TdApi.InputMessageText(TdApi.FormattedText(command, emptyArray()), null, false)
        transport.sendRequest(TdApi.SendMessage().also { it.chatId = me.id; it.inputMessageContent = content })
    }

    /** Send a minimal failed-Vault-unlock alert to this account's Saved Messages (UTC ISO-8601). */
    suspend fun sendVaultSecurityAlert(attemptCount: Int, atMillis: Long) {
        val me = transport.sendRequest(TdApi.GetMe())
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val stamp = fmt.format(Date(atMillis))
        val content = TdApi.InputMessageText(
            TdApi.FormattedText("Vault security alert: failed passphrase attempt #$attemptCount at $stamp.", emptyArray()),
            null,
            false,
        )
        transport.sendRequest(TdApi.SendMessage().also {
            it.chatId = me.id
            it.inputMessageContent = content
        })
    }

    /** Clear all local per-account state (channels, sync state, Room rows, metadata, caches). */
    suspend fun clearAccountState() = withContext(Dispatchers.IO) {
        discardPrefetched()
        thumbnailCache.evictAll()
        sharpCache.evictAll()
        database.telegramFileDao().deleteAll()
        database.pendingUploadDao().deleteAll()
        prefs.edit().clear().commit()
        context.getSharedPreferences("sync_state", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("account_info", Context.MODE_PRIVATE).edit().clear().commit()
        recycleBin.clearAll()
        releaseMetadata.clearAll()
        Unit
    }

    suspend fun logout() {
        transport.sendRequest(TdApi.LogOut())
        clearAccountState()
    }

    // ---- Category channel management --------------------------------------

    private val prefs by lazy {
        context.getSharedPreferences("category_channels", Context.MODE_PRIVATE)
    }
    private val channelMutex = Mutex()

    /** Stored Telegram chat id for [category], or null if none was created yet. */
    private fun loadChannelId(category: FileCategory): Long? =
        if (prefs.contains(category.name)) prefs.getLong(category.name, 0L) else null

    /** Stored Telegram chat id for the single dedicated private Vault channel, if configured. */
    private fun loadVaultChannelId(): Long? =
        if (prefs.contains(VAULT_CHANNEL_KEY)) prefs.getLong(VAULT_CHANNEL_KEY, 0L) else null

    /** Scan the user's broadcast channels to rediscover an existing dedicated Vault channel after reinstall. */
    private suspend fun findExistingVaultChannelId(): Long? {
        val channels = runCatching { listChannels() }.getOrElse { emptyList() }
        for (choice in channels) {
            if (VaultDisguise.isVaultChannelTitle(choice.title) && runCatching { isAdmin(choice.chatId) }.getOrDefault(false)) {
                return choice.chatId
            }
        }
        return null
    }

    /** Single private broadcast channel dedicated to encrypted Vault payloads and encrypted index backups. */
    private suspend fun getOrCreateVaultChannelId(): Long =
        channelMutex.withLock {
            loadVaultChannelId()?.let { return@withLock it }
            findExistingVaultChannelId()?.let { found ->
                prefs.edit().putLong(VAULT_CHANNEL_KEY, found).apply()
                return@withLock found
            }
            val chat = transport.sendRequest(
                TdApi.CreateNewSupergroupChat().also {
                    it.title = VaultDisguise.CHANNEL_TITLE
                    it.isChannel = true
                    it.description = VaultDisguise.CHANNEL_DESCRIPTION
                },
            )
            // A brand-new channel has nothing old to clean up.
            prefs.edit().putLong(VAULT_CHANNEL_KEY, chat.id).putBoolean(VAULT_DISGUISE_DONE_KEY, true).apply()
            chat.id
        }

    /** Stored chat id of the Private channel, if one was created (or found) on this phone. */
    private fun loadPrivateChannelId(): Long? =
        if (prefs.contains(PrivateChannel.PREFS_KEY)) prefs.getLong(PrivateChannel.PREFS_KEY, 0L) else null


    fun privateHistory(): PrivateHistorySource = object : PrivateHistorySource {
        override suspend fun page(fromMessageId: Long, limit: Int): List<PrivateHistoryItem> {
            val chatId = loadPrivateChannelId() ?: return emptyList()
            val history = transport.sendRequest(
                TdApi.GetChatHistory().also {
                    it.chatId = chatId
                    it.fromMessageId = fromMessageId
                    it.offset = 0
                    it.limit = limit
                    it.onlyLocal = false
                },
            )
            return history.messages?.filterNotNull().orEmpty().map { m ->
                when (val c = m.content) {
                    is TdApi.MessageVideo -> PrivateHistoryItem(chatId, m.id, c.caption?.text.orEmpty(), (c.video?.duration ?: 0) * 1000L)
                    is TdApi.MessageDocument -> PrivateHistoryItem(chatId, m.id, c.caption?.text.orEmpty(), 0L)
                    is TdApi.MessagePhoto -> PrivateHistoryItem(chatId, m.id, c.caption?.text.orEmpty(), 0L)
                    else -> PrivateHistoryItem(chatId, m.id, "", 0L)
                }
            }
        }
    }

    /** True when [chatId] is the Private channel; the file sync and pickers must never touch it. */
    fun isPrivateChannel(chatId: Long): Boolean = loadPrivateChannelId() == chatId

    /**
     * The Private channel: reuse the stored one, else one found by its neutral title (a creation that
     * was interrupted, or a reinstall), else create it once and archive it. Never creates a second one.
     */
    private suspend fun getOrCreatePrivateChannelId(): Long =
        channelMutex.withLock {
            val id = loadPrivateChannelId()
                ?: findExistingPrivateChannelId()?.also { prefs.edit().putLong(PrivateChannel.PREFS_KEY, it).apply() }
                ?: transport.sendRequest(
                    TdApi.CreateNewSupergroupChat().also {
                        it.title = PrivateChannel.TITLE
                        it.isChannel = true
                        it.description = PrivateChannel.DESCRIPTION
                    },
                ).id.also { prefs.edit().putLong(PrivateChannel.PREFS_KEY, it).apply() }
            if (!prefs.getBoolean(PrivateChannel.ARCHIVED_KEY, false)) {
                // Failure is not fatal: uploads still work and the archive step is retried next time.
                runCatching {
                    transport.sendRequest(
                        TdApi.AddChatToList().also {
                            it.chatId = id
                            it.chatList = TdApi.ChatListArchive()
                        },
                    )
                }.onSuccess { prefs.edit().putBoolean(PrivateChannel.ARCHIVED_KEY, true).apply() }
            }
            id
        }

    private suspend fun findExistingPrivateChannelId(): Long? {
        val channels = runCatching { listChannels() }.getOrElse { emptyList() }
        for (choice in channels) {
            if (PrivateChannel.isPrivateChannelTitle(choice.title) && runCatching { isAdmin(choice.chatId) }.getOrDefault(false)) {
                return choice.chatId
            }
        }
        return null
    }

    /**
     * Send [fileUri] to the Private channel and remember it only in the hash ledger. No files-table
     * row, no thumbnail, no caption and no log line about the file. Returns false when the ledger
     * says this file was already sent (nothing is uploaded then). A failure part-way writes nothing
     * to the ledger, so the next try starts clean.
     */
    suspend fun uploadPrivate(
        fileUri: Uri,
        onPrepared: (suspend () -> Unit)? = null,
        onProgress: ((Int) -> Unit)? = null,
        labels: List<com.example.telegramstorage.scan.Label> = emptyList(),
    ): Boolean {
        requireUploadAllowed()
        val ledger = database.privateSentLedgerDao()
        val identity = withContext(Dispatchers.IO) {
            PrivateIdentity.hash(fileUri.toString(), querySize(fileUri), queryModifiedMillis(fileUri))
        }
        return withHashLock(identity) {
            if (ledger.count(identity) > 0) return@withHashLock false
            val (pickedName, mime) = withContext(Dispatchers.IO) {
                queryDisplayName(fileUri).let { it to resolveMime(fileUri, it) }
            }
            checkUploadable(fileUri, pickedName)
            val (cacheFile, _) = copyToCache(fileUri, pickedName)
            try {
                val scanned = if (labels.isEmpty()) {
                    try {
                        privateLabeler.label(cacheFile, mime)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                } else {
                    null
                }
                val finalLabels = scanned?.labels ?: labels
                onPrepared?.invoke()
                val sent = sendFileToPrivateChannel(cacheFile, mime, onProgress, com.example.telegramstorage.scan.LabelTaxonomy.captionFor(finalLabels))
                val scan = scanned?.let { com.example.telegramstorage.upload.PrivateScan(it.score, it.version) }
                privateUploader.onSent(identity, sent.copy(durationMs = if (sent.durationMs > 0) sent.durationMs else scanned?.durationMs ?: 0L), finalLabels, scan)
                true
            } finally {
                cacheFile.parentFile?.deleteRecursively()
            }
        }
    }

    /** Sends [cacheFile] to the Private channel with no caption and no thumbnail. Waits for Telegram to confirm. */
    private suspend fun sendFileToPrivateChannel(
        cacheFile: File,
        mime: String,
        onProgress: ((Int) -> Unit)?,
        caption: String = "",
    ): com.example.telegramstorage.upload.PrivateSend {
        val channelId = getOrCreatePrivateChannelId()
        ensureChat(channelId)
        val size = cacheFile.length()
        val asMedia = UploadFormat.asMedia(context)
        val meta = if (asMedia && mime in VIDEO_MIMES) videoMeta(cacheFile) else null
        if (meta == null && mime.startsWith("video/")) {
            // No file name here on purpose: this is the Private path.
            Log.w(TAG, "Private: video sent as a document (asMedia=$asMedia, mime=$mime, listed=${mime in VIDEO_MIMES})")
        }
        val content: TdApi.InputMessageContent = if (meta != null) {
            TdApi.InputMessageVideo().also { m ->
                m.video = localFile(cacheFile)
                m.addedStickerFileIds = IntArray(0)
                m.duration = meta.durationSec
                m.width = meta.width
                m.height = meta.height
                m.supportsStreaming = true
                m.caption = formattedText(caption)
            }
        } else {
            TdApi.InputMessageDocument().also {
                it.document = localFile(cacheFile)
                it.disableContentTypeDetection = true
                it.caption = formattedText(caption)
            }
        }
        val message = sendAndWait(channelId, content, size, onProgress)
        return com.example.telegramstorage.upload.PrivateSend(message.id, message.chatId, (meta?.durationSec ?: 0) * 1000L)
    }

    /**
     * Move a file the app lists into the Private channel. Fast path: Telegram copies the message to the
     * Private channel on its own servers (no download, no upload, no data through the phone), and only
     * after Telegram confirms the copy is the normal copy deleted (Telegram message and list row, no
     * trash). If Telegram refuses the copy (for example the source channel restricts forwarding) the old
     * path is used: download, send, then delete. The ledger row is written before the delete, so if the
     * delete fails (offline, no rights) a retry skips the copy and just finishes the delete. The file
     * never exists only in a half-moved state: it is in the list until the Private copy is confirmed.
     */
    suspend fun moveToPrivate(file: TelegramFile, onProgress: ((Int) -> Unit)? = null) {
        requireUploadAllowed()
        if (isPrivateChannel(file.channelId)) return // already private; the list never holds these rows
        val ledger = database.privateSentLedgerDao()
        val identity = PrivateIdentity.hash("library:${file.channelId}:${file.messageId}", file.fileSize, 0L)
        withHashLock(identity) {
            if (ledger.count(identity) == 0) {
                try {
                    copyToPrivateOnServer(file)
                    onProgress?.invoke(100)
                } catch (e: TdError) {
                    // Copy refused or not confirmed: the orphan (if any) is already cleaned up. Fall back.
                    moveToPrivateByReupload(file, onProgress)
                }
                ledger.insert(PrivateSentEntry(identity, System.currentTimeMillis()))
            }
            deleteFiles(listOf(file))
        }
    }

    /**
     * Copies [file]'s message into the Private channel inside Telegram (forward as a copy, so there is no
     * "Forwarded from" header, and without the caption) and waits until Telegram confirms it. On any
     * failure the unconfirmed copy is deleted again and the error is rethrown; the original is untouched.
     */
    private suspend fun copyToPrivateOnServer(file: TelegramFile) {
        val privateChannel = getOrCreatePrivateChannelId()
        ensureChat(privateChannel)
        ensureChat(file.channelId)
        // Subscribe BEFORE forwarding so a "send succeeded" that beats the response is not missed.
        val events = Channel<SendEvent>(Channel.UNLIMITED)
        val collector = uploadScope.launch(start = CoroutineStart.UNDISPATCHED) {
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
        var pendingId = 0L
        var confirmed = false
        try {
            val forwarded = transport.sendRequest(
                TdApi.ForwardMessages().also {
                    it.chatId = privateChannel
                    it.fromChatId = file.channelId
                    it.messageIds = longArrayOf(file.messageId)
                    it.sendCopy = true
                    it.removeCaption = true // Private items carry no caption (name, date and hash stay out)
                },
            )
            // The entry is null when Telegram refused to copy this message.
            val sent = forwarded.messages?.firstOrNull()?.takeIf { it.id != 0L }
                ?: throw TdError(-1, "Telegram could not copy the file", UiText.of(R.string.move_not_confirmed))
            pendingId = sent.id
            val finished = withTimeoutOrNull(MOVE_CONFIRM_TIMEOUT_MS) {
                var done = false
                while (!done) {
                    val event = events.receive()
                    if (event.oldMessageId != pendingId) continue
                    when (event) {
                        is SendEvent.Failed -> throw event.error
                        is SendEvent.Aborted -> throw event.error
                        is SendEvent.Succeeded -> done = true
                    }
                }
                true
            }
            if (finished == null) {
                throw TdError(-1, "Telegram did not confirm the move in time", UiText.of(R.string.move_not_confirmed))
            }
            confirmed = true
        } catch (e: Throwable) {
            if (!confirmed && pendingId != 0L) {
                withContext(NonCancellable) { deleteMessageIdsQuietly(privateChannel, longArrayOf(pendingId)) }
            }
            throw e
        } finally {
            collector.cancel()
            events.close()
        }
    }

    /** Slow fallback for [moveToPrivate]: download the file, send it to Private, wait for confirmation. */
    private suspend fun moveToPrivateByReupload(file: TelegramFile, onProgress: ((Int) -> Unit)?) {
        val source = File(fetchForViewing(file, onProgress))
        val dir = File(context.cacheDir, "uploads/${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val copy = File(dir, FileNames.sanitize(file.fileName))
            withContext(Dispatchers.IO) {
                source.inputStream().use { src -> copy.outputStream().use { dst -> copyWithCancellation(src, dst) } }
            }
            sendFileToPrivateChannel(copy, file.mimeType, onProgress)
        } finally {
            dir.deleteRecursively()
        }
    }

    /** Last-modified time of [uri] in milliseconds (0 when the provider does not say). Part of the ledger identity. */
    private fun queryModifiedMillis(uri: Uri): Long {
        try {
            context.contentResolver.query(
                uri, arrayOf(android.provider.MediaStore.MediaColumns.DATE_MODIFIED), null, null, null,
            )?.use { c -> if (c.moveToFirst() && !c.isNull(0)) return c.getLong(0) * 1000L }
        } catch (ignored: Exception) {
        }
        try {
            context.contentResolver.query(
                uri, arrayOf(android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null,
            )?.use { c -> if (c.moveToFirst() && !c.isNull(0)) return c.getLong(0) }
        } catch (ignored: Exception) {
        }
        return 0L
    }

    /**
     * Create a private broadcast channel for [category] and remember its chat id.
     * (TDLib: CreateNewSupergroupChat with isChannel = true returns the chat.)
     */
    suspend fun createCategoryChannel(category: FileCategory, title: String): Long {
        val chat = transport.sendRequest(
            TdApi.CreateNewSupergroupChat().also {
                it.title = title
                it.isChannel = true
                it.description = "Storage for ${category.name.lowercase()} files"
            },
        )
        val chatId = chat.id
        prefs.edit().putLong(category.name, chatId).apply()
        return chatId
    }

    /** Stored channel for [category], creating it on first use. */
    private suspend fun getOrCreateChannelId(category: FileCategory): Long =
        channelMutex.withLock {
            loadChannelId(category) ?: createCategoryChannel(category, channelTitle(category))
        }

    private fun channelTitle(category: FileCategory) =
        "TG Storage - ${category.name.lowercase().replaceFirstChar { it.uppercase() }}"

    /**
     * Create the private channel for every category that doesn't have one yet.
     * Returns the categories that were created now. Progress is saved per channel, so if
     * Telegram rate-limits us part-way, calling this again continues where it stopped.
     */
    suspend fun setupChannels(): List<FileCategory> {
        val created = mutableListOf<FileCategory>()
        for (category in FileCategory.values()) {
            channelMutex.withLock {
                if (loadChannelId(category) == null) {
                    createCategoryChannel(category, channelTitle(category))
                    created += category
                }
            }
        }
        return created
    }

    /** True if [category] already has a channel. */
    fun hasChannel(category: FileCategory): Boolean = loadChannelId(category) != null

    // ---- Refresh / sync ----------------------------------------------------

    data class RefreshResult(val added: Int, val removed: Int, val channelConfigured: Boolean)

    private val refreshMutex = Mutex()

    /**
     * Reconcile the local list for [category] with its Telegram channel:
     * drop rows whose message was deleted in Telegram, and add documents that are in
     * the channel but not in Room (e.g. uploaded from another device).
     */
    suspend fun refresh(category: FileCategory): RefreshResult {
        return refreshMutex.withLock {
            val channelId = loadChannelId(category)
                ?: return@withLock RefreshResult(0, 0, channelConfigured = false)
            ensureChat(channelId)
            val removed = channelSync.removeDeleted(channelId)
            // Read the recycle bin once and pass hidden IDs directly into importNew so trashed
            // messages are never briefly re-inserted and deleted.
            val hiddenMessageIds = recycleBin.all().asSequence()
                .filter { it.file.channelId == channelId }
                .map { it.file.messageId }.toHashSet()
            val added = channelSync.importNew(channelId, category, excludedMessageIds = hiddenMessageIds)
            RefreshResult(added, removed, channelConfigured = true)
        }
    }

    /** Reconciliation with the channel lives in [ChannelSync] (unit tested without Room). */
    private val channelSync by lazy {
        val daoStore = DaoSyncStore(dao)
        val recycleAwareStore = object : SyncStore by daoStore {
            // Keep the sync watermark when every local row is temporarily hidden in the recycle bin.
            override suspend fun countInChannel(channelId: Long): Int = daoStore.countInChannel(channelId) +
                recycleBin.all().count { it.file.channelId == channelId }
        }
        ChannelSync(
            transport,
            recycleAwareStore,
            PrefsSyncState(context.getSharedPreferences("sync_state", Context.MODE_PRIVATE)),
        )
    }

    /**
     * Confirm [chatId] is a broadcast channel where this account is creator or administrator with
     * post and delete rights. Permission/not-found errors return false; transient/network errors
     * propagate so the caller doesn't misreport an offline error as "not an admin".
     */
    suspend fun isAdmin(chatId: Long): Boolean {
        return try {
            val me = transport.sendRequest(TdApi.GetMe())
            val chat = transport.sendRequest(TdApi.GetChat(chatId))
            val type = chat.type as? TdApi.ChatTypeSupergroup ?: return false
            if (!type.isChannel) return false
            val admins = transport.sendRequest(
                TdApi.GetSupergroupMembers(type.supergroupId, TdApi.SupergroupMembersFilterAdministrators(), 0, 200),
            )
            val mine = admins.members?.firstOrNull {
                (it?.memberId as? TdApi.MessageSenderUser)?.userId == me.id
            } ?: return false
            when (val status = mine.status) {
                is TdApi.ChatMemberStatusCreator -> true
                is TdApi.ChatMemberStatusAdministrator ->
                    status.rights?.let { it.canPostMessages && it.canDeleteMessages } ?: false
                else -> false
            }
        } catch (e: TdError) {
            if (e.code == 400 || e.code == 403 || e.code == 404) false else throw e
        }
    }

    // ---- Capture date <-> caption ------------------------------------------

    /**
     * Caption text: optional file name line, then "Taken: <date>" and "SHA-256: <hex>" so both
     * survive a re-sync and reach other devices. The hash is what lets a second phone recognise a
     * file that was uploaded from this one (see [parseHash]).
     */
    private fun captionText(name: String?, taken: Date?, hash: String?, source: String? = null): String =
        listOfNotNull(
            name,
            taken?.let { "Taken: " + java.text.SimpleDateFormat(TAKEN_FORMAT, java.util.Locale.US).format(it) },
            source?.let { SOURCE_LINE_PREFIX + it },
            hash?.let { HASH_LINE_PREFIX + it },
        ).joinToString("\n")


    // ---- Upload ------------------------------------------------------------

    /** How a photo/video is sent as real media instead of a plain file. */
    private class MediaPlan(
        val fileName: String,
        val mime: String,
        val build: (LocalThumb?) -> TdApi.InputMessageContent,
    )

    /** Result of [upload]: [alreadyUploaded] means the same bytes were uploaded before, so nothing was sent. */
    data class UploadOutcome(val file: TelegramFile, val alreadyUploaded: Boolean)

    /**
     * Ref-counted per-hash locks so uploads of different files run side by side while identical
     * bytes serialize and entries are pruned once no upload references that hash.
     */
    private class RefMutex {
        val mutex = Mutex()
        val refs = AtomicInteger(0)
    }
    private val hashLocks = ConcurrentHashMap<String, RefMutex>()

    private suspend fun <T> withHashLock(hash: String, block: suspend () -> T): T {
        val entry = hashLocks.compute(hash) { _, existing ->
            (existing ?: RefMutex()).also { it.refs.incrementAndGet() }
        }!!
        return try {
            entry.mutex.withLock { block() }
        } finally {
            hashLocks.computeIfPresent(hash) { _, existing ->
                if (existing.refs.decrementAndGet() <= 0) null else existing
            }
        }
    }

    /** A file that is copied, hashed and previewed, ready to send (see [prepare]). */
    private class Prepared(
        val cacheFile: File,
        val hash: String,
        val pickedName: String,
        val mime: String,
        val takenAt: Date?,
        val sourceTag: String?,
        val localThumb: LocalThumb?,
        val copyHashMs: Long,
        val thumbMs: Long,
        /** Set when the same bytes are already stored; nothing is sent then. */
        val duplicateOf: TelegramFile?,
    )

    /**
     * Everything before the send: size/space check, private copy + SHA-256, duplicate lookup, capture
     * date and preview. Runs all ContentResolver/filesystem I/O on [Dispatchers.IO]. On any failure
     * the private copy is removed again.
     */
    private suspend fun prepare(fileUri: Uri, category: FileCategory): Prepared {
        val t0 = SystemClock.elapsedRealtime()
        val (pickedName, mime) = withContext(Dispatchers.IO) {
            val name = queryDisplayName(fileUri)
            name to resolveMime(fileUri, name)
        }
        // Refuse early (before any copying) if the file is over Telegram's limit or won't fit on disk.
        checkUploadable(fileUri, pickedName)
        val (cacheFile, hash) = copyToCache(fileUri, pickedName)
        val t1 = SystemClock.elapsedRealtime()
        try {
            val existing = dao.findByHash(hash)
            if (existing != null) return Prepared(cacheFile, hash, pickedName, mime, null, null, null, t1 - t0, 0L, existing)
            // When the photo/video was taken (EXIF, gallery date, last-modified); null for other files.
            val takenAt = withContext(Dispatchers.IO) { CaptureDate.find(context, fileUri, cacheFile, category) }
            val sourceTag = withContext(Dispatchers.IO) { SourceTagResolver.forUri(context, fileUri) }
            // Small preview (~10-25 KB) so the gallery can show a picture instead of a file icon.
            val localThumb = withContext(Dispatchers.IO) {
                ThumbMaker.make(context, fileUri, category, cacheFile.parentFile!!)
            }
            return Prepared(
                cacheFile, hash, pickedName, mime, takenAt, sourceTag, localThumb,
                t1 - t0, SystemClock.elapsedRealtime() - t1, null,
            )
        } catch (e: Throwable) {
            cacheFile.parentFile?.deleteRecursively()
            throw e
        }
    }

    /** Files prepared ahead of their turn, keyed by "$uri|$category". Only small files: each holds a private copy on disk. */
    private val prefetched = ConcurrentHashMap<String, Deferred<Prepared>>()

    private fun prefetchKey(uri: Uri, category: FileCategory): String = "${uri}|${category.name}"

    /**
     * Start preparing [uri] in the background so [upload] finds it ready. Ignored for files that are
     * big or of unknown size (the extra copy would cost too much disk) and when already started.
     */
    fun prefetch(uri: Uri, category: FileCategory) {
        val key = prefetchKey(uri, category)
        if (prefetched.containsKey(key)) return
        val size = querySize(uri)
        if (size <= 0 || size > PREFETCH_MAX_BYTES) return
        if (!NetworkPolicy.canUpload(context)) return
        prefetched.computeIfAbsent(key) { uploadScope.async { prepare(uri, category) } }
    }

    /** Drop every prefetched file that was not used (the upload run ended) and delete its private copy. */
    fun discardPrefetched() {
        val all = prefetched.values.toList()
        prefetched.clear()
        if (all.isEmpty()) return
        uploadScope.launch {
            for (d in all) {
                d.cancel()
                val done = try { d.await() } catch (_: Throwable) { null }
                done?.cacheFile?.parentFile?.deleteRecursively()
            }
        }
    }

    /**
     * The prefetched result for [fileUri]/[category], or null when there is none or it failed.
     * If the caller itself is cancelled while awaiting, the prefetch job is cancelled and its
     * cache directory is cleaned up so nothing leaks on disk.
     */
    private suspend fun awaitPrefetched(fileUri: Uri, category: FileCategory): Prepared? {
        val deferred = prefetched.remove(prefetchKey(fileUri, category)) ?: return null
        return try {
            deferred.await()
        } catch (e: CancellationException) {
            deferred.cancel()
            uploadScope.launch(Dispatchers.IO) {
                val done = try { deferred.await() } catch (_: Throwable) { null }
                done?.cacheFile?.parentFile?.deleteRecursively()
            }
            throw e
        } catch (_: Throwable) {
            currentCoroutineContext().ensureActive()
            null
        }
    }

    /**
     * Upload [fileUri] (a content:// URI from the system file picker) under [category], wait for
     * Telegram to confirm delivery, then persist metadata to Room.
     *
     * With "Send photos and videos as media" ON (default) images go out as Telegram photos and
     * videos as streamable videos. Photos are recompressed by Telegram; videos keep their original
     * bytes. Anything Telegram cannot take as media (HEIC/GIF, photos over 10 MB, odd sizes,
     * unreadable video) is sent as an original file. With the setting OFF everything is sent as an
     * untouched original file.
     *
     * [onPrepared] is called once the file is ready and about to be sent (the worker uses it to start
     * preparing the next queued file meanwhile); [onProgress] gets 0..100 while sending.
     */
    suspend fun upload(
        fileUri: Uri,
        category: FileCategory,
        onPrepared: (suspend () -> Unit)? = null,
        onProgress: ((Int) -> Unit)? = null,
    ): UploadOutcome {
        requireUploadAllowed()
        // TDLib reads from a filesystem path, and content:// URIs have none, so the picked document
        // is streamed into a private cache copy first (possibly already done by [prefetch]).
        val prepared = awaitPrefetched(fileUri, category) ?: prepare(fileUri, category)
        return try {
            withHashLock(prepared.hash) { send(prepared, category, onPrepared, onProgress) }
        } finally {
            prepared.cacheFile.parentFile?.deleteRecursively()
        }
    }

    /** The locked part of an upload: duplicate re-check, send, wait for confirmation, store the row. */
    private suspend fun send(
        p: Prepared,
        category: FileCategory,
        onPrepared: (suspend () -> Unit)?,
        onProgress: ((Int) -> Unit)?,
    ): UploadOutcome {
        // Checked again under the hash lock: an earlier copy of this file may have stored the same bytes meanwhile.
        (p.duplicateOf ?: dao.findByHash(p.hash))?.let { return UploadOutcome(it, alreadyUploaded = true) }
        onPrepared?.invoke()
        val cacheFile = p.cacheFile
        val hash = p.hash
        val takenAt = p.takenAt
        val sourceTag = p.sourceTag
        val localThumb = p.localThumb
        val mime = p.mime
        val t2 = SystemClock.elapsedRealtime()
        val size = cacheFile.length()
        val channelId = getOrCreateChannelId(category)
        ensureChat(channelId)
        val t3 = SystemClock.elapsedRealtime()

        var name = p.pickedName
        var storedMime = mime
        val plan = if (UploadFormat.asMedia(context)) planMedia(cacheFile, category, mime, p.pickedName, takenAt, hash, sourceTag) else null
        val finalMessage: TdApi.Message = if (plan != null) {
            try {
                sendAndWait(channelId, plan.build(localThumb), size, onProgress).also {
                    name = plan.fileName
                    storedMime = plan.mime
                }
            } catch (e: TdError) {
                // Wi-Fi/charging loss and network problems are not the format's fault; a 400 is
                // Telegram refusing the media, so send the original file instead.
                if (e.code != 400) throw e
                sendAndWait(channelId, documentContent(cacheFile, localThumb, takenAt, hash, sourceTag), size, onProgress)
            }
        } else {
            sendAndWait(channelId, documentContent(cacheFile, localThumb, takenAt, hash, sourceTag), size, onProgress)
        }

        val t4 = SystemClock.elapsedRealtime()
        if (BuildConfig.DEBUG) {
            Log.d(
                "UploadTiming",
                "Upload ${size / 1024} KiB: copy+hash=${p.copyHashMs}ms thumb/meta=${p.thumbMs}ms " +
                    "chat=${t3 - t2}ms send=${t4 - t3}ms total=${p.copyHashMs + p.thumbMs + (t4 - t2)}ms",
            )
        }
        val messageId = finalMessage.id
        val finalContent = finalMessage.content
        val (thumbId, mini) = previewOf(finalContent)
        val file = TelegramFile(
            fileName = name,
            fileSize = mainFileOf(finalContent)?.size?.takeIf { it > 0 } ?: size,
            mimeType = storedMime,
            category = category,
            channelId = channelId,
            messageId = messageId,
            fileId = extractRemoteFileId(finalMessage),
            status = FileStatus.UPLOADED,
            thumbFileId = thumbId,
            miniThumb = mini,
            takenAt = takenAt,
            contentHash = hash,
            sourceTag = sourceTag,
        )
        val dbId = dao.insertIfAbsent(file)
        if (dbId == -1L) {
            // Lost a race with an identical row: clean up the just-sent duplicate message in Telegram.
            withContext(NonCancellable) {
                deleteMessageIdsQuietly(channelId, longArrayOf(messageId))
            }
            val existing = dao.findByHash(hash)
                ?: throw TdError(-1, "Could not save the uploaded file", UiText.of(R.string.error_upload_not_saved))
            return UploadOutcome(existing, alreadyUploaded = true)
        }
        // Only mark verified when Telegram stored original bytes (not a recompressed MessagePhoto).
        if (finalContent !is TdApi.MessagePhoto) {
            releaseMetadata.markVerified(dbId)
        }
        return UploadOutcome(file.copy(id = dbId), alreadyUploaded = false)
    }

    private fun localFile(file: File): TdApi.InputFile = TdApi.InputFileLocal(file.absolutePath)

    private fun thumbInput(t: LocalThumb?): TdApi.InputThumbnail? =
        t?.let { TdApi.InputThumbnail(localFile(it.file), it.width, it.height) }

    private fun formattedText(text: String) = TdApi.FormattedText(text, emptyArray<TdApi.TextEntity>())

    /** The original bytes as a file (never re-encoded). */
    private fun documentContent(file: File, thumb: LocalThumb?, taken: Date?, hash: String, source: String?): TdApi.InputMessageContent =
        TdApi.InputMessageDocument().also {
            it.document = localFile(file)
            it.disableContentTypeDetection = true
            it.thumbnail = thumbInput(thumb)
            // The caption holds the taken date (photos/videos only) and the content hash; the file
            // name is the document's own name, so it is not repeated here.
            it.caption = formattedText(captionText(null, taken, hash, source))
        }

    /** Decide whether [file] can go out as a photo or a video; null means "send as a file". */
    private suspend fun planMedia(file: File, category: FileCategory, mime: String, name: String, taken: Date?, hash: String, source: String?): MediaPlan? =
        withContext(Dispatchers.IO) {
            when (category) {
                FileCategory.IMAGES -> {
                    if (mime !in PHOTO_MIMES || file.length() > MAX_PHOTO_BYTES) return@withContext null
                    val (w, h) = imageSize(file, mime) ?: return@withContext null
                    // Telegram's photo limits: width + height <= 10000, aspect ratio <= 20.
                    if (w + h > 10_000 || maxOf(w, h) > 20 * minOf(w, h)) return@withContext null
                    // Telegram stores photos as JPEG, so the saved name must say so.
                    val storedName = if (mime == "image/jpeg") name else name.substringBeforeLast('.', name) + ".jpg"
                    MediaPlan(storedName, "image/jpeg") {
                        TdApi.InputMessagePhoto().also { m ->
                            m.photo = localFile(file)
                            m.addedStickerFileIds = IntArray(0)
                            m.width = w
                            m.height = h
                            m.caption = formattedText(captionText(storedName, taken, hash, source))
                        }
                    }
                }
                FileCategory.VIDEOS -> {
                    if (mime !in VIDEO_MIMES) {
                        Log.w(TAG, "Video sent as a document: type not supported as video (mime=$mime)")
                        return@withContext null
                    }
                    val meta = videoMeta(file) ?: run {
                        Log.w(TAG, "Video sent as a document: could not read its duration/size (mime=$mime)")
                        return@withContext null
                    }
                    MediaPlan(name, mime) { thumb ->
                        TdApi.InputMessageVideo().also { m ->
                            m.video = localFile(file)
                            m.thumbnail = thumbInput(thumb)
                            m.addedStickerFileIds = IntArray(0)
                            m.duration = meta.durationSec
                            m.width = meta.width
                            m.height = meta.height
                            m.supportsStreaming = true
                            m.caption = formattedText(captionText(name, taken, hash, source))
                        }
                    }
                }
                else -> null
            }
        }

    /** Displayed (EXIF-rotated) width and height of an image file, or null if it cannot be read. */
    private fun imageSize(file: File, mime: String): Pair<Int, Int>? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var w = bounds.outWidth
        var h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        if (mime == "image/jpeg") {
            try {
                when (ExifInterface(file.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_ROTATE_270,
                    ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_TRANSVERSE,
                    -> { val t = w; w = h; h = t }
                    else -> Unit
                }
            } catch (ignored: Exception) {
            }
        }
        return w to h
    }

    private class VideoMeta(val durationSec: Int, val width: Int, val height: Int)

    /**
     * The file's type for deciding photo / video / document. The provider's own answer is used when it is
     * specific, but document-tree and some MediaStore URIs report nothing or `application/octet-stream`,
     * and that used to turn real videos into plain documents. In that case (or when the provider names a
     * non-video type for a known video extension) the type is taken from the file extension instead.
     */
    private fun resolveMime(uri: Uri, name: String): String {
        val reported = try { context.contentResolver.getType(uri)?.lowercase() } catch (e: Exception) { null }
        val generic = reported == null || reported == "application/octet-stream" || reported == "binary/octet-stream"
        val ext = name.substringAfterLast('.', "").lowercase()
        val byExt = if (ext.isEmpty()) null else android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        return when {
            reported != null && reported in VIDEO_MIMES -> reported
            byExt != null && byExt in VIDEO_MIMES -> byExt
            generic -> byExt ?: "application/octet-stream"
            else -> reported ?: "application/octet-stream"
        }
    }

    private fun videoMeta(file: File): VideoMeta? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(file.absolutePath)
            val ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null
            var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return null
            var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return null
            val rotation = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rotation == 90 || rotation == 270) { val t = w; w = h; h = t }
            if (w <= 0 || h <= 0) null else VideoMeta((ms / 1000).toInt().coerceAtLeast(1), w, h)
        } catch (e: Exception) {
            null
        } finally {
            try { r.release() } catch (ignored: Exception) {}
        }
    }

    /**
     * Send [content] to [channelId] and wait until Telegram confirms delivery (see [sendAndAwaitDelivery]).
     * If Wi-Fi drops mid-upload while Wi-Fi-only mode is on, the send is stopped instead of
     * finishing on mobile data.
     */
    private suspend fun sendAndWait(
        channelId: Long,
        content: TdApi.InputMessageContent,
        localSize: Long,
        onProgress: ((Int) -> Unit)?,
    ): TdApi.Message = try {
        transport.sendAndAwaitDelivery(
            scope = uploadScope,
            channelId = channelId,
            content = content,
            localSize = localSize,
            onProgress = onProgress,
            abortErrors = merge(
                NetworkPolicy.wifiFlow(context)
                    .filter { onWifi -> !onWifi && NetworkPolicy.isWifiOnly(context) }
                    .map { TdError(TD_ERROR_WIFI_LOST, WIFI_LOST_MESSAGE, UiText.of(R.string.upload_wifi_lost)) },
                com.example.telegramstorage.release.UploadPolicy.chargingFlow(context)
                    .filter { charging -> !charging && com.example.telegramstorage.release.UploadPolicy.chargingOnly(context) }
                    .map { TdError(TD_ERROR_CHARGING_LOST, CHARGING_REQUIRED_MESSAGE, UiText.of(R.string.upload_charging_lost)) },
            ),
        )
    } catch (e: TdError) {
        if (e.uiText == null) {
            when (e.code) {
                TD_ERROR_WIFI_LOST -> throw TdError(e.code, e.errorMessage, UiText.of(R.string.upload_wifi_lost))
                TD_ERROR_CHARGING_LOST -> throw TdError(e.code, e.errorMessage, UiText.of(R.string.upload_charging_lost))
            }
        }
        throw e
    }

    /** Human file name of a picked document (falls back to the last path segment). */
    private fun queryDisplayName(uri: Uri): String {
        val fromProvider = try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (e: Exception) {
            null
        }
        return FileNames.sanitize(fromProvider ?: uri.lastPathSegment)
    }

    /**
     * Copy [uri]'s bytes into cache/uploads/<random>/<name> and return that file together with the
     * SHA-256 (hex) of its bytes, computed in the same pass so the file is only read once.
     */
    private suspend fun copyToCache(uri: Uri, name: String): Pair<File, String> = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "uploads/${UUID.randomUUID()}").apply { mkdirs() }
        val out = File(dir, FileNames.sanitize(name))
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw TdError(-1, "Cannot open the selected file", UiText.of(R.string.error_cannot_open_file))
            val digest = MessageDigest.getInstance("SHA-256")
            DigestInputStream(input, digest).use { src ->
                out.outputStream().use { dst -> copyWithCancellation(src, dst) }
            }
            out to digest.digest().joinToString("") { "%02x".format(it) }
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw if (e is TdError || e is CancellationException) e else {
                TdError(-1, "Could not read the selected file: ${e.message}", UiText.of(R.string.error_cannot_read_file, e.displayReason()))
            }
        }
    }

    /**
     * True if the bytes behind any of [uris] are already in Telegram (or waiting in the recycle bin).
     * Several URIs because Android can hand out the same photo with or without its location data, and an
     * earlier manual upload may have sent either one. The library should be refreshed from the channel first.
     */
    suspend fun isAlreadyStored(vararg uris: Uri): Boolean = withContext(Dispatchers.IO) {
        val binned = recycleBin.all().mapNotNull { it.file.contentHash }.toHashSet()
        uris.distinct().any { uri ->
            val hash = hashOf(uri)
            hash != null && (hash in binned || dao.findByHash(hash) != null)
        }
    }

    /** SHA-256 (hex) of the bytes behind [uri], or null if it cannot be read (the upload then reports why). */
    private suspend fun hashOf(uri: Uri): String? = try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private suspend fun copyWithCancellation(src: java.io.InputStream, dst: java.io.OutputStream) {
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = src.read(buffer)
            if (n < 0) break
            dst.write(buffer, 0, n)
        }
    }

    /** Size of the picked file in bytes, or -1 if the provider does not say. */
    private fun querySize(uri: Uri): Long {
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) return c.getLong(0)
            }
        } catch (ignored: Exception) {
        }
        return try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        } catch (e: Exception) {
            -1L
        }
    }

    /** Telegram's per-file upload limit for this account: 2000 MiB, or 4000 MiB with Premium. */
    private suspend fun uploadLimitBytes(): Long {
        val prefs = context.getSharedPreferences("account_info", Context.MODE_PRIVATE)
        val premium = try {
            transport.sendRequest(TdApi.GetMe()).isPremium
                .also { prefs.edit().putBoolean("is_premium", it).apply() }
        } catch (e: TdError) {
            prefs.getBoolean("is_premium", false) // offline: use what we saw last time
        }
        return if (premium) PREMIUM_UPLOAD_LIMIT else UPLOAD_LIMIT
    }

    /** Throws a readable TdError if [uri] is over Telegram's limit or the cache copy won't fit on disk. */
    private suspend fun checkUploadable(uri: Uri, name: String) {
        val size = querySize(uri)
        if (size <= 0) return // unknown size: the copy itself will fail cleanly if the disk is full
        val limit = uploadLimitBytes()
        if (size > limit) {
            val canGoHigher = limit == UPLOAD_LIMIT
            throw TdError(
                ERR_TOO_LARGE,
                "$name is ${formatBytes(size)}, over Telegram's ${formatBytes(limit)} limit" +
                    if (canGoHigher) " (Telegram Premium raises it to 4 GB)." else ".",
                UiText.of(
                    if (canGoHigher) R.string.error_upload_too_large_premium else R.string.error_upload_too_large,
                    name, formatBytes(size), formatBytes(limit),
                ),
            )
        }
        val free = context.cacheDir.usableSpace
        if (free < size + SPACE_MARGIN) {
            throw TdError(
                ERR_NO_SPACE,
                "Not enough free space to upload $name: needs ${formatBytes(size + SPACE_MARGIN)}, " +
                    "${formatBytes(free)} free. Free some space and retry.",
                UiText.of(R.string.error_no_space_upload, name, formatBytes(size + SPACE_MARGIN), formatBytes(free)),
            )
        }
    }

    private fun formatBytes(b: Long) = android.text.format.Formatter.formatShortFileSize(context, b)

    /**
     * Make sure TDLib has [chatId] in its cache (loads chats if needed, tolerating 404 when all
     * chats are already loaded). If the stored category channel no longer exists, clears the stale
     * preference so the user can recreate or re-link it cleanly.
     */
    private suspend fun ensureChat(chatId: Long) {
        try {
            transport.sendRequest(TdApi.GetChat(chatId))
            return
        } catch (_: TdError) {
            // Try loading chat list first.
        }
        try {
            transport.sendRequest(TdApi.LoadChats(TdApi.ChatListMain(), 200))
        } catch (e: TdError) {
            if (e.code != 404) throw e
        }
        try {
            transport.sendRequest(TdApi.GetChat(chatId))
        } catch (e: TdError) {
            if (e.code == 400 || e.code == 403 || e.code == 404) {
                channelMutex.withLock {
                    FileCategory.values().forEach { cat ->
                        if (loadChannelId(cat) == chatId) prefs.edit().remove(cat.name).apply()
                    }
                    if (loadVaultChannelId() == chatId) prefs.edit().remove(VAULT_CHANNEL_KEY).apply()
                    if (loadPrivateChannelId() == chatId) prefs.edit().remove(PrivateChannel.PREFS_KEY).remove(PrivateChannel.ARCHIVED_KEY).apply()
                }
            }
            throw e
        }
    }

    /** Telegram's remote file id of a sent message's main file (document, video or largest photo size). */
    private fun extractRemoteFileId(message: TdApi.Message): String? =
        mainFileOf(message.content)?.remote?.id

    // ---- Download ----------------------------------------------------------

    private val activeTdFileUsers = ConcurrentHashMap<Int, AtomicInteger>()

    private suspend fun <T> withTdFileRef(tdFileId: Int, block: suspend () -> T): T {
        acquireTdFileRef(tdFileId)
        return try {
            block()
        } finally {
            releaseTdFileRef(tdFileId)
        }
    }

    private fun acquireTdFileRef(tdFileId: Int) {
        activeTdFileUsers.compute(tdFileId) { _, existing ->
            (existing ?: AtomicInteger(0)).also { it.incrementAndGet() }
        }
    }

    private fun releaseTdFileRef(tdFileId: Int) {
        activeTdFileUsers.computeIfPresent(tdFileId) { _, existing ->
            if (existing.decrementAndGet() <= 0) null else existing
        }
    }

    // ---- Video streaming -----------------------------------------------------

    /**
     * Where [file] is already complete on this phone (saved to Downloads, or fully in TDLib's
     * cache), or null if playing it means streaming from Telegram.
     */
    suspend fun completedLocalPath(file: TelegramFile): String? {
        file.localPath?.takeIf { isAvailable(it) }?.let { return it }
        return runCatching {
            val local = transport.sendRequest(TdApi.GetFile(resolveTdFileId(file))).local
            local?.path?.takeIf { local.isDownloadingCompleted && it.isNotEmpty() && File(it).exists() }
        }.getOrNull()
    }

    /**
     * Opens [file] for playback while it downloads: the player asks for byte ranges and only those
     * parts are fetched from Telegram first, so playback (and seeking) starts almost at once.
     * Close the returned stream when the screen goes away; that stops the background download.
     */
    suspend fun openVideoStream(file: TelegramFile): TelegramStream {
        val tdFileId = resolveTdFileId(file)
        acquireTdFileRef(tdFileId)
        try {
            val td = transport.sendRequest(TdApi.GetFile(tdFileId))
            val size = sequenceOf(td.size, td.expectedSize, file.fileSize).firstOrNull { it > 0L }
                ?: throw TdError(-1, "Unknown size for ${file.fileName}", UiText.of(R.string.viewer_cannot_play))
            return TelegramStream(tdFileId, size, ::readStreamPart, ::closeVideoStream)
        } catch (e: Throwable) {
            releaseTdFileRef(tdFileId)
            throw e
        }
    }

    /** Fetches (if needed) and returns up to [length] bytes of a streamed file starting at [position]. */
    private suspend fun readStreamPart(tdFileId: Int, position: Long, length: Int): ByteArray {
        val td = transport.sendRequest(
            TdApi.DownloadFile().also {
                it.fileId = tdFileId
                it.priority = STREAM_PRIORITY
                it.offset = position
                it.limit = maxOf(length.toLong(), STREAM_CHUNK_BYTES)
                // Returns once this part is on the phone; the rest keeps loading in the background.
                it.synchronous = true
            },
        )
        if (td.local?.isDownloadingCompleted != true &&
            td.local?.canBeDownloaded == false
        ) {
            throw TdError(-1, "Telegram cannot stream this file", UiText.of(R.string.viewer_cannot_play))
        }
        return transport.sendRequest(
            TdApi.ReadFilePart().also {
                it.fileId = tdFileId
                it.offset = position
                it.count = length.toLong()
            },
        ).data ?: ByteArray(0)
    }

    private suspend fun closeVideoStream(tdFileId: Int) {
        try {
            transport.sendRequest(TdApi.CancelDownloadFile(tdFileId, false))
        } catch (_: Exception) {
        } finally {
            releaseTdFileRef(tdFileId)
        }
    }

    private suspend fun deleteTdFileIfUnused(tdFileId: Int) {
        val users = activeTdFileUsers[tdFileId]?.get() ?: 0
        if (users <= 1) {
            try {
                transport.sendRequest(TdApi.DeleteFile(tdFileId))
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun deleteMessageIdsQuietly(chatId: Long, ids: LongArray) {
        if (ids.isEmpty()) return
        try {
            transport.sendRequest(
                TdApi.DeleteMessages().also {
                    it.chatId = chatId
                    it.messageIds = ids
                    it.revoke = true
                },
            )
        } catch (_: Exception) {
        }
    }

    /**
     * Download [file] from Telegram and save it to the public Downloads/Telegram Storage folder
     * (Android 10+) or the app's external files dir (older Android). The name is sanitised and made
     * unique, and TDLib's own copy is deleted afterwards (if no other operation is using it) so the
     * file is not stored twice. Uses targeted [TelegramFileDao.setLocalPath] so concurrent edits to
     * other columns (keepForever, lastOpenedAt) are never clobbered.
     */
    suspend fun requestDownload(file: TelegramFile, onProgress: ((Int) -> Unit)? = null): String {
        // Already saved and still there: don't create "name (1)" copies.
        file.localPath?.takeIf { isAvailable(it) }?.let { return it }

        val tdFileId = resolveTdFileId(file)
        return withTdFileRef(tdFileId) {
            // The download needs room twice (TDLib's copy + the saved copy) until TDLib's copy is deleted.
            val need = file.fileSize * 2 + SPACE_MARGIN
            val free = context.filesDir.usableSpace
            if (file.fileSize > 0 && free < need) {
                throw TdError(
                    ERR_NO_SPACE,
                    "Not enough free space to download ${file.fileName}: needs ${formatBytes(need)}, ${formatBytes(free)} free.",
                    UiText.of(R.string.error_no_space_download, file.fileName, formatBytes(need), formatBytes(free)),
                )
            }

            // Asynchronous download that reports progress and is cancelled in TDLib if this coroutine is.
            val result = transport.downloadAndAwait(tdFileId, file.fileSize, onProgress)
            val completed = result.local?.isDownloadingCompleted ?: false
            val srcPath = result.local?.path
            if (!completed || srcPath.isNullOrEmpty()) {
                throw TdError(-1, "Download did not complete for ${file.fileName}", UiText.of(R.string.error_download_incomplete, file.fileName))
            }

            val location = withContext(Dispatchers.IO) { saveCopy(File(srcPath), file) }
            try {
                // The saved copy is complete: free TDLib's duplicate if no other caller holds it.
                deleteTdFileIfUnused(tdFileId)
                dao.setLocalPath(file.id, location, FileStatus.DOWNLOADED)
            } catch (e: CancellationException) {
                withContext(NonCancellable + Dispatchers.IO) { deleteSavedLocation(location) }
                throw e
            }
            location
        }
    }

    private fun deleteSavedLocation(location: String) {
        try {
            if (location.startsWith("content://")) {
                context.contentResolver.delete(Uri.parse(location), null, null)
            } else {
                File(location).delete()
            }
        } catch (_: Exception) {
        }
    }

    // ---- Download tracking (survives the screen being recreated) -----------

    private val _downloads = MutableStateFlow<Map<Long, Int>>(emptyMap())
    private val downloadJobs = ConcurrentHashMap<Long, Deferred<String>>()

    /** Progress of each running download by [TelegramFile.id]: 0..100, or -1 while it has no size yet. */
    val downloads: StateFlow<Map<Long, Int>> = _downloads.asStateFlow()

    /** The running download of file [id], if any (so a recreated screen can wait for it again). */
    fun activeDownload(id: Long): Deferred<String>? = downloadJobs[id]?.takeIf { it.isActive }

    /**
     * Start (or join) the download of [file]. Uses atomic map insertion so concurrent callers share
     * a single job and removing on completion never removes a newer job for the same id.
     */
    fun startDownload(file: TelegramFile): Deferred<String> {
        var created: Deferred<String>? = null
        val job = downloadJobs.compute(file.id) { _, existing ->
            if (existing != null && existing.isActive) {
                existing
            } else {
                lateinit var self: Deferred<String>
                self = uploadScope.async(start = CoroutineStart.LAZY) {
                    try {
                        _downloads.update { it + (file.id to -1) }
                        requestDownload(file) { percent -> _downloads.update { it + (file.id to percent) } }
                    } finally {
                        _downloads.update { it - file.id }
                        downloadJobs.remove(file.id, self)
                    }
                }
                created = self
                self
            }
        }!!
        created?.start()
        return job
    }

    fun cancelDownload(id: Long) {
        downloadJobs[id]?.cancel()
    }

    private suspend fun saveCopy(src: File, file: TelegramFile): String {
        val name = FileNames.sanitize(file.fileName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name) // MediaStore adds " (1)" on a name clash
                put(MediaStore.MediaColumns.MIME_TYPE, file.mimeType.ifBlank { "application/octet-stream" })
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Telegram Storage")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw TdError(-1, "Could not create a file in Downloads", UiText.of(R.string.error_downloads_folder))
            try {
                (resolver.openOutputStream(uri) ?: throw IOException("Cannot write to Downloads")).use { dst ->
                    src.inputStream().use { copyWithCancellation(it, dst) }
                }
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                try { resolver.delete(uri, null, null) } catch (_: Exception) {}
                throw if (e is CancellationException) e else saveFailed(file, e)
            }
            return uri.toString()
        }
        val destDir = context.getExternalFilesDir(null)
            ?: throw TdError(-1, "No external files dir", UiText.of(R.string.error_no_save_folder))
        val dest = FileNames.createUnique(destDir, name)
        try {
            src.inputStream().use { i -> dest.outputStream().use { o -> copyWithCancellation(i, o) } }
        } catch (e: Exception) {
            dest.delete()
            throw if (e is CancellationException) e else saveFailed(file, e)
        }
        return dest.absolutePath
    }

    private fun saveFailed(file: TelegramFile, cause: Exception) = TdError(
        -1,
        "Could not save ${file.fileName}: ${cause.message}",
        UiText.of(R.string.error_save_failed, file.fileName, cause.displayReason()),
    )

    /** True if a saved location (content:// Uri string or absolute path) can still be read. */
    fun isAvailable(location: String): Boolean =
        if (location.startsWith("content://")) {
            try {
                context.contentResolver.openAssetFileDescriptor(Uri.parse(location), "r")?.use { true } ?: false
            } catch (e: Exception) {
                false
            }
        } else File(location).exists()

    /** A Uri other apps can open: the content Uri itself, or a FileProvider Uri for a private file. */
    fun contentUriFor(location: String): Uri =
        if (location.startsWith("content://")) Uri.parse(location)
        else androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", File(location))

    /** Opens a saved location for reading. */
    fun openLocal(location: String): java.io.InputStream? =
        if (location.startsWith("content://")) context.contentResolver.openInputStream(Uri.parse(location))
        else File(location).inputStream()

    /** Human-readable place the file was saved, for a toast. */
    fun displayLocation(location: String): UiText =
        if (location.startsWith("content://")) UiText.of(R.string.download_location_downloads) else UiText.Raw(location)

    /**
     * TDLib's downloadFile needs its numeric file id, not the remote string id
     * we store. Resolve it from the remote id, or from the message as fallback.
     */
    private suspend fun resolveTdFileId(file: TelegramFile): Int {
        // The message first: it carries a current file reference, which a stored remote id may not.
        try {
            ensureChat(file.channelId)
            val msg = transport.sendRequest(TdApi.GetMessage(file.channelId, file.messageId))
            mainFileOf(msg.content)?.let { return it.id }
        } catch (ignored: TdError) {
            // fall through to the stored remote id
        }
        file.fileId?.let { remoteId ->
            try {
                return transport.sendRequest(TdApi.GetRemoteFile(remoteId, null)).id
            } catch (ignored: TdError) {
                // reported below
            }
        }
        throw TdError(-1, "Could not find ${file.fileName} on Telegram", UiText.of(R.string.error_download_not_found, file.fileName))
    }

    /**
     * Every TDLib file id that can reach [file]: the one from its message (current file reference)
     * and the one from the stored remote id, without duplicates. Throws if neither can be found.
     */
    private suspend fun resolveTdFileCandidates(file: TelegramFile): List<Int> {
        val ids = LinkedHashSet<Int>()
        try {
            ensureChat(file.channelId)
            val msg = transport.sendRequest(TdApi.GetMessage(file.channelId, file.messageId))
            mainFileOf(msg.content)?.let { ids.add(it.id) }
        } catch (ignored: TdError) {
            // use the stored remote id below
        }
        file.fileId?.let { remoteId ->
            try {
                ids.add(transport.sendRequest(TdApi.GetRemoteFile(remoteId, null)).id)
            } catch (ignored: TdError) {
                // reported below if nothing else was found
            }
        }
        if (ids.isEmpty()) {
            throw TdError(-1, "Could not find ${file.fileName} on Telegram", UiText.of(R.string.error_download_not_found, file.fileName))
        }
        return ids.toList()
    }

    // ---- Previews ----------------------------------------------------------

    private val thumbnailCache = LruCache<String, String>(256)

    /**
     * Local path of [file]'s small preview image, downloading it first if needed.
     * Works on mobile data too: thumbnails are tiny (a few KB each). Returns null if none exists.
     */
    suspend fun thumbnailPath(file: TelegramFile): String? {
        // Photos: use a size sharp enough to read text, even for rows saved with the old 320 px preview.
        if (file.category == FileCategory.IMAGES && file.messageId > 0) sharpPhotoPath(file)?.let { return it }
        val remoteId = file.thumbFileId ?: return null
        thumbnailCache.get(remoteId)?.let { cached ->
            if (File(cached).exists()) return cached else thumbnailCache.remove(remoteId)
        }
        return try {
            val id = transport.sendRequest(TdApi.GetRemoteFile(remoteId, null)).id
            val res = transport.sendRequest(
                TdApi.DownloadFile().also {
                    it.fileId = id
                    it.priority = 1
                    it.offset = 0
                    it.limit = 0
                    it.synchronous = true
                },
            )
            res.local?.takeIf { it.isDownloadingCompleted }?.path?.also { path ->
                thumbnailCache.put(remoteId, path)
            }
        } catch (_: TdError) {
            null
        }
    }

    private val sharpCache = LruCache<Long, String>(256)

    /** Downloads the ~800 px size of a photo message (one extra lookup, then cached); null if it cannot. */
    private suspend fun sharpPhotoPath(file: TelegramFile): String? {
        sharpCache.get(file.id)?.let { cached ->
            if (File(cached).exists()) return cached else sharpCache.remove(file.id)
        }
        return try {
            ensureChat(file.channelId)
            val msg = transport.sendRequest(TdApi.GetMessage(file.channelId, file.messageId))
            val fileId = when (val content = msg.content) {
                is TdApi.MessagePhoto -> {
                    val sizes = photoSizes(content)
                    (sizes.firstOrNull { maxOf(it.width, it.height) >= SHARP_PHOTO_PX } ?: sizes.lastOrNull())?.photo?.id
                }
                // Sent as a file: Telegram's own preview is at most 320 px, so use the original if it is small enough.
                is TdApi.MessageDocument -> content.document?.document?.takeIf { canPreviewOriginal(file) }?.id
                else -> null
            } ?: return null
            val res = transport.sendRequest(
                TdApi.DownloadFile().also {
                    it.fileId = fileId
                    it.priority = 1
                    it.offset = 0
                    it.limit = 0
                    it.synchronous = true
                },
            )
            res.local?.takeIf { it.isDownloadingCompleted }?.path?.also { sharpCache.put(file.id, it) }
        } catch (_: TdError) {
            null
        }
    }

    private fun canPreviewOriginal(file: TelegramFile): Boolean {
        val heif = file.fileName.endsWith(".heic", true) || file.fileName.endsWith(".heif", true)
        if (heif && android.os.Build.VERSION.SDK_INT < 28) return false
        val limit = if (NetworkPolicy.isOnUnmeteredWifi(context)) WIFI_PREVIEW_BYTES else MOBILE_PREVIEW_BYTES
        return file.fileSize in 1..limit
    }

    /** Files and bytes stored per category, from the local list (empty categories are not returned). */
    suspend fun usageByCategory(): List<CategoryUsage> = dao.usageByCategory()

    // ---- Free up space ------------------------------------------------------

    /** Names of files already in Telegram with a recorded content hash. */
    suspend fun uploadedNamesWithHash(): Set<String> = dao.uploadedNamesWithHash().toHashSet()

    /** Rows in Telegram whose original-bytes SHA-256 is in [hashes]. */
    suspend fun uploadedByHashes(hashes: Collection<String>): List<TelegramFile> =
        hashes.distinct().chunked(FREE_UP_QUERY_CHUNK).flatMap { dao.uploadedByHashes(it) }

    /**
     * Asks Telegram which of [files] still exist right now, so "Free up space" never removes a phone
     * copy whose only other copy was deleted from the channel. Returns the ids of rows that exist.
     * A channel that cannot be checked counts as "not confirmed".
     */
    suspend fun confirmedOnTelegram(files: List<TelegramFile>): Set<Long> {
        val confirmed = HashSet<Long>()
        for ((channelId, inChannel) in files.groupBy { it.channelId }) {
            if (runCatching { ensureChat(channelId) }.isFailure) continue
            for (chunk in inChannel.chunked(100)) {
                val messages = runCatching {
                    transport.sendRequest(TdApi.GetMessages(channelId, chunk.map { it.messageId }.toLongArray())).messages
                }.getOrNull() ?: continue
                if (messages.size != chunk.size) continue
                chunk.forEachIndexed { i, f ->
                    val m = messages[i]
                    if (m != null && mainFileOf(m.content) != null) confirmed += f.id
                }
            }
        }
        return confirmed
    }

    /**
     * "Backup health": asks Telegram, 100 messages at a time, whether every file in the library is still
     * there and can be downloaded. Nothing is downloaded. [onProgress] gets (checked, total).
     * A channel or request that fails marks its files UNCHECKED instead of guessing.
     */
    suspend fun checkBackupHealth(onProgress: (Int, Int) -> Unit = { _, _ -> }): HealthReport = withContext(Dispatchers.IO) {
        val files = dao.allFiles().first().filter { it.messageId > 0 }
        val items = ArrayList<HealthItem>(files.size)
        var done = 0
        onProgress(0, files.size)
        for ((channelId, inChannel) in files.groupBy { it.channelId }) {
            val chatOk = runCatching { ensureChat(channelId) }.isSuccess
            for (chunk in inChannel.chunked(100)) {
                currentCoroutineContext().ensureActive()
                val messages = if (!chatOk) null else runCatching {
                    transport.sendRequest(TdApi.GetMessages(channelId, chunk.map { it.messageId }.toLongArray())).messages
                }.getOrNull()
                if (messages == null || messages.size != chunk.size) {
                    chunk.forEach { items += HealthItem(it, HealthStatus.UNCHECKED) }
                } else {
                    chunk.forEachIndexed { i, f ->
                        val m = messages[i]
                        val remote = mainFileOf(m?.content)
                        val kind = when (m?.content) {
                            is TdApi.MessageDocument -> RemoteKind.DOCUMENT
                            is TdApi.MessageVideo -> RemoteKind.VIDEO
                            is TdApi.MessagePhoto -> RemoteKind.PHOTO
                            else -> RemoteKind.OTHER
                        }
                        val remoteSize = remote?.let { if (it.size > 0) it.size.toLong() else it.expectedSize.toLong() } ?: 0L
                        items += HealthItem(
                            f,
                            BackupHealthLogic.classify(m != null, remote != null, kind, remoteSize, f.fileSize),
                        )
                    }
                }
                done += chunk.size
                onProgress(done, files.size)
            }
        }
        HealthReport(System.currentTimeMillis(), items)
    }

    /** Size of TDLib's file cache on this phone (mostly previews), or null if TDLib can't say (not logged in, offline start). */
    suspend fun tdlibCacheBytes(): Long? = try {
        transport.sendRequest(TdApi.GetStorageStatistics().also { it.chatLimit = 0 }).size
    } catch (_: TdError) {
        null
    }

    /**
     * Empty TDLib's file cache on this phone: grid previews AND the photos/videos/documents that
     * the in-app viewer downloaded. Skips clearing while downloads are actively running so in-flight
     * files are not evicted mid-transfer. Returns the bytes freed, or null if skipped/unavailable.
     */
    suspend fun clearPreviewCache(): Long? {
        if (downloadJobs.values.any { it.isActive } || activeTdFileUsers.isNotEmpty()) return null
        val before = tdlibCacheBytes()
        transport.sendRequest(
            TdApi.OptimizeStorage().also {
                it.size = 0L
                it.ttl = 0
                it.count = 0
                it.immunityDelay = 0
                it.fileTypes = arrayOf(
                    TdApi.FileTypeThumbnail(),
                    TdApi.FileTypePhoto(),
                    TdApi.FileTypeVideo(),
                    TdApi.FileTypeDocument(),
                    TdApi.FileTypeUnknown(),
                )
                it.chatIds = LongArray(0)
                it.excludeChatIds = LongArray(0)
                it.returnDeletedFileStatistics = false
                it.chatLimit = 0
            },
        )
        thumbnailCache.evictAll()
        sharpCache.evictAll()
        val after = tdlibCacheBytes()
        return if (before != null && after != null) (before - after).coerceAtLeast(0L) else null
    }

    companion object {
        /** How long the viewer's downloaded copy stays after the viewer closes. */
        const val VIEWED_COPY_KEEP_MS = 60_000L
        private const val VIEWED_PREFS = "viewed_previews"
        private const val VIEWED_KEY = "ids"
        private const val SHARP_PHOTO_PX = 800
        private const val WIFI_PREVIEW_BYTES = 20L * 1024 * 1024
        private const val MOBILE_PREVIEW_BYTES = 3L * 1024 * 1024
        private const val VAULT_CIPHERTEXT_DOWNLOAD_DIR = "vault_ciphertext_downloads"
        private const val VAULT_BACKUP_UPLOAD_DIR = "vault_backup_upload"
        private const val VAULT_CHANNEL_KEY = "VAULT_CHANNEL"
        private const val VAULT_DISGUISE_DONE_KEY = "vault_disguise_v1_done"
        private const val FREE_UP_QUERY_CHUNK = 500
        private const val STREAM_PRIORITY = 32
        private const val STREAM_CHUNK_BYTES = 1L * 1024 * 1024
        private const val VAULT_DISGUISE_MAX_PAGES = 200
        private const val TAG = "TelegramRepository"
        private const val TAG_VAULT_DISGUISE = "VaultDisguise"
        private const val VAULT_BACKUP_MAX_BYTES = 64L * 1024 * 1024 + 32_768L
        private val VAULT_REMOTE_NAME_REGEX = Regex("^([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.enc|[a-z0-9]{24}(\\.enc|\\.bin)?)$")
        private const val CHAT_LIST_PAGE_SIZE = 100
        private const val MAX_CHAT_LIST_PAGES = 50
        private const val MAX_LISTED_CHATS = 5000
        private const val DELETE_VERIFY_ATTEMPTS = 6
        private const val DELETE_VERIFY_DELAY_MS = 500L

        /** Telegram only takes photos up to 10 MB, and only common formats are sent as photos. */
        private const val MAX_PHOTO_BYTES = 10L * 1024 * 1024
        private val PHOTO_MIMES = setOf("image/jpeg", "image/png", "image/webp")
        private val VIDEO_MIMES = setOf(
            "video/mp4", "video/quicktime", "video/3gpp", "video/3gpp2", "video/x-m4v", "video/webm", "video/x-matroska",
        )
        /** Telegram's per-file limits: 4000 / 8000 parts of 512 KiB. */
        private const val UPLOAD_LIMIT = 2000L * 1024 * 1024
        private const val PREMIUM_UPLOAD_LIMIT = 4000L * 1024 * 1024
        /** Headroom kept free on top of a file's size (thumbnails, TDLib bookkeeping). */
        private const val SPACE_MARGIN = 50L * 1024 * 1024
        /** Kotlin's copyTo defaults to 8 KiB, which is slow for multi-GB videos through a ContentResolver. */
        private const val COPY_BUFFER_BYTES = 256 * 1024
        private const val MOVE_CONFIRM_TIMEOUT_MS = 5 * 60_000L
        /** Largest file prepared ahead of its turn (each prefetched file holds a full private copy on disk). */
        private const val PREFETCH_MAX_BYTES = 300L * 1024 * 1024
        const val ERR_TOO_LARGE = -3
        const val ERR_NO_SPACE = -4
        const val WIFI_REQUIRED_MESSAGE = "Waiting for Wi-Fi. Uploads are set to Wi-Fi only (change in Settings)."
        const val WIFI_LOST_MESSAGE = "Upload stopped because Wi-Fi was lost. Try again on Wi-Fi."
        const val CHARGING_REQUIRED_MESSAGE = "Upload paused because charging is required by your upload rule."
    }

    /** Internal scope for background prefetches, downloads, and delivery collectors. */
    private val uploadScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    /** Keeps two Vault channel clean-ups from running at the same time. */
    private val vaultDisguiseMutex = Mutex()
}
