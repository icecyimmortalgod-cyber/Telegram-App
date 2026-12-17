package com.example.telegramstorage.data

import com.example.telegramstorage.api.FakeTdTransport
import com.example.telegramstorage.api.TdError
import kotlinx.coroutines.runBlocking
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.TreeMap

/**
 * The sync is where a bug would silently drop or duplicate rows, so these tests drive
 * [ChannelSync] against a fake channel that behaves like TDLib (history newest first, the `from`
 * message included, null for deleted ids) and an in-memory store.
 */
class ChannelSyncTest {

    private val channelId = -1001L
    private val td = FakeTdTransport()
    private val channel = FakeChannel(td)
    private val store = InMemoryStore()
    private val state = InMemoryState()

    private fun sync(window: Int = ChannelSync.DELETION_CHECK_WINDOW) = ChannelSync(td, store, state, window)

    // ---- importNew ---------------------------------------------------------

    @Test
    fun firstSyncImportsTheWholeChannelAcrossPages() = runBlocking {
        for (id in 1L..250L) channel.add(document(id))

        val added = sync().importNew(channelId, FileCategory.PDFS)

        assertEquals(250, added)
        assertEquals((1L..250L).toList(), store.messageIds())
        assertEquals(250L, state.newestSynced(channelId))
    }

    @Test
    fun laterSyncOnlyFetchesWhatIsNew() = runBlocking {
        for (id in 1L..250L) channel.add(document(id))
        sync().importNew(channelId, FileCategory.PDFS)
        for (id in 251L..255L) channel.add(document(id))
        channel.historyRequests = 0

        val added = sync().importNew(channelId, FileCategory.PDFS)

        assertEquals(5, added)
        assertEquals(1, channel.historyRequests) // the first page already reaches a known message
        assertEquals(255L, state.newestSynced(channelId))
        assertEquals(255, store.files.size)
    }

    @Test
    fun aSyncWithNothingNewAddsNothingAndKeepsTheWatermark() = runBlocking {
        for (id in 1L..10L) channel.add(document(id))
        sync().importNew(channelId, FileCategory.PDFS)

        assertEquals(0, sync().importNew(channelId, FileCategory.PDFS))
        assertEquals(10L, state.newestSynced(channelId))
        assertEquals(10, store.files.size)
    }

    @Test
    fun rowsThisDeviceUploadedItselfAreNotImportedAgainOrOverwritten() = runBlocking {
        channel.add(document(5, name = "from-channel.pdf"))
        channel.add(document(6))
        store.files += stored(messageId = 5, name = "uploaded-here.pdf", hash = "abc")

        val added = sync().importNew(channelId, FileCategory.PDFS)

        assertEquals(1, added)
        val five = store.files.single { it.messageId == 5L }
        assertEquals("uploaded-here.pdf", five.fileName)
        assertEquals("abc", five.contentHash) // the hash from our own upload survives
    }

    @Test
    fun aStaleWatermarkDoesNotHideTheChannelAfterTheTableWasWiped() = runBlocking {
        for (id in 1L..20L) channel.add(document(id))
        state.setNewestSynced(channelId, 999_999L) // left over from before the wipe; store is empty

        assertEquals(20, sync().importNew(channelId, FileCategory.PDFS))
        assertEquals((1L..20L).toList(), store.messageIds())
    }

    @Test
    fun anInterruptedImportKeepsItsRowsDoesNotAdvanceTheWatermarkAndResumesWithoutDuplicates() = runBlocking {
        for (id in 1L..250L) channel.add(document(id))
        channel.failOnHistoryRequest = 2

        try {
            sync().importNew(channelId, FileCategory.PDFS)
            fail("the failing page should surface as an error")
        } catch (e: TdError) {
            assertEquals(500, e.code)
        }
        assertEquals(100, store.files.size) // the first page was saved
        assertEquals(0L, state.newestSynced(channelId)) // but the import is not marked as done

        channel.failOnHistoryRequest = null
        val added = sync().importNew(channelId, FileCategory.PDFS)

        assertEquals(150, added)
        assertEquals(250, store.files.size)
        assertEquals((1L..250L).toList(), store.messageIds()) // every message exactly once
        assertEquals(250L, state.newestSynced(channelId))
    }

    @Test
    fun messagesThatAreNotFilesAreSkippedButTheWatermarkStillAdvances() = runBlocking {
        channel.add(text(1))
        channel.add(text(2))

        assertEquals(0, sync().importNew(channelId, FileCategory.PDFS))
        assertEquals(2L, state.newestSynced(channelId))
    }

    @Test
    fun anEmptyChannelImportsNothing() = runBlocking {
        assertEquals(0, sync().importNew(channelId, FileCategory.PDFS))
        assertEquals(0L, state.newestSynced(channelId))
    }

    @Test
    fun vaultDocumentsAndExcludedRecycleBinMessagesAreSkipped() = runBlocking {
        channel.add(document(1, name = "normal.pdf"))
        channel.add(document(2, name = "abcd1234", caption = VAULT_CAPTION_MARKER))
        channel.add(document(3, name = "trashed.pdf"))

        val added = sync().importNew(channelId, FileCategory.PDFS, excludedMessageIds = setOf(3L))

        assertEquals(1, added)
        assertEquals(listOf(1L), store.messageIds())
        assertEquals(3L, state.newestSynced(channelId))
    }

    @Test
    fun newStyleVaultFilesWithoutCaptionAreSkipped() = runBlocking {
        channel.add(document(1, name = "notes.dat"))
        channel.add(document(2, name = "a1b2c3d4e5f6g7h8.dat", mime = "application/octet-stream"))
        channel.add(document(3, name = "a1b2c3d4e5f6g7h8i9j0.dat", mime = "application/octet-stream"))

        val added = sync().importNew(channelId, FileCategory.PDFS)

        assertEquals(1, added)
        assertEquals(listOf(1L), store.messageIds())
    }

    // ---- content hash in the caption (cross-device duplicate detection) -----

    private val hashA = "a".repeat(64)
    private val hashB = "b".repeat(64)

    @Test
    fun importedRowsGetTheirContentHashFromTheCaption() = runBlocking {
        channel.add(document(1, caption = HASH_LINE_PREFIX + hashA))
        channel.add(document(2)) // uploaded before hashes were written: no hash

        assertEquals(2, sync().importNew(channelId, FileCategory.PDFS))

        assertEquals(hashA, store.files.single { it.messageId == 1L }.contentHash)
        assertNull(store.files.single { it.messageId == 2L }.contentHash)
    }

    @Test
    fun aHashLineDoesNotBecomeTheFileNameAndDoesNotHideTheTakenDate() {
        val caption = "IMG_0001.jpg\nTaken: 2024-05-17 10:30:00 +0000\n$HASH_LINE_PREFIX$hashA"
        val file = messageToFile(photo(5, sizes = listOf(Triple(800, 600, "p")), caption = caption), channelId, FileCategory.IMAGES)!!
        assertEquals("IMG_0001.jpg", file.fileName)
        assertEquals(1715941800000L, file.takenAt!!.time)
        assertEquals(hashA, file.contentHash)

        val onlyHash = messageToFile(photo(6, sizes = listOf(Triple(800, 600, "p")), caption = HASH_LINE_PREFIX + hashA), channelId, FileCategory.IMAGES)!!
        assertEquals("photo_6.jpg", onlyHash.fileName)
        assertEquals(hashA, onlyHash.contentHash)
    }

    @Test
    fun onlyAWellFormedHashLineIsRead() {
        assertEquals(hashA, parseHash(HASH_LINE_PREFIX + hashA))
        assertEquals(hashA, parseHash(HASH_LINE_PREFIX + hashA.uppercase())) // stored lowercase
        assertNull(parseHash(HASH_LINE_PREFIX + "abc123"))                   // too short
        assertNull(parseHash(HASH_LINE_PREFIX + "z".repeat(64)))             // not hex
        assertNull(parseHash("Hash: $hashA"))                                // wrong prefix
    }

    @Test
    fun theSameFileTwiceInTheChannelIsImportedTwiceButOnlyOneRowOwnsTheHash() = runBlocking {
        channel.add(document(1, caption = HASH_LINE_PREFIX + hashA))
        channel.add(document(2, caption = HASH_LINE_PREFIX + hashA)) // same bytes, uploaded from another phone
        channel.add(document(3, caption = HASH_LINE_PREFIX + hashB))

        assertEquals(3, sync().importNew(channelId, FileCategory.PDFS))

        assertEquals(3, store.files.size)
        assertEquals(1, store.files.count { it.contentHash == hashA })
        assertEquals(1, store.files.count { it.contentHash == hashB })
    }

    @Test
    fun aHashThisPhoneAlreadyStoresIsNotGivenToTheImportedCopy() = runBlocking {
        store.files += stored(messageId = 5, name = "mine.pdf", hash = hashA)
        channel.add(document(6, caption = HASH_LINE_PREFIX + hashA))

        assertEquals(1, sync().importNew(channelId, FileCategory.PDFS))

        assertEquals(hashA, store.files.single { it.messageId == 5L }.contentHash)
        assertNull(store.files.single { it.messageId == 6L }.contentHash)
    }

    // ---- removeDeleted -----------------------------------------------------

    @Test
    fun rowsWhoseMessageWasDeletedInTelegramAreRemoved() = runBlocking {
        for (id in listOf(10L, 20L, 30L)) store.files += stored(messageId = id)
        channel.add(document(10))
        channel.add(document(30)) // 20 was deleted in Telegram

        assertEquals(1, sync().removeDeleted(channelId))
        assertEquals(listOf(10L, 30L), store.messageIds())
    }

    @Test
    fun nothingIsRemovedWhenTheReplyDoesNotLineUpWithTheRequest() = runBlocking {
        for (id in listOf(10L, 20L, 30L)) store.files += stored(messageId = id)
        td.on(TdApi.GetMessages::class.java) {
            // One message for three ids: cannot tell which one is which.
            TdApi.Messages().also { m -> m.totalCount = 1; m.messages = arrayOf(document(10)) }
        }

        assertEquals(0, sync().removeDeleted(channelId))
        assertEquals(3, store.files.size)
    }

    @Test
    fun aFailedLookupRemovesNothingAndLeavesTheCursorAlone() = runBlocking {
        for (id in listOf(10L, 20L)) store.files += stored(messageId = id)
        state.setDeletionCursor(channelId, 5L)
        td.fail(TdApi.GetMessages::class.java, TdError(500, "Internal error"))

        try {
            sync().removeDeleted(channelId)
            fail("expected the lookup error to surface")
        } catch (e: TdError) {
            // expected
        }
        assertEquals(2, store.files.size)
        assertEquals(5L, state.deletionCursor(channelId)) // retried from the same place next time
    }

    @Test
    fun theDeletionCheckWalksTheFilesInWindowsAndWrapsAround() = runBlocking {
        val ids = listOf(10L, 20L, 30L, 40L, 50L)
        for (id in ids) store.files += stored(messageId = id)
        for (id in ids - 40L) channel.add(document(id)) // 40 was deleted in Telegram
        val sync = sync(window = 2)

        assertEquals(0, sync.removeDeleted(channelId)) // checks 10, 20
        assertEquals(20L, state.deletionCursor(channelId))

        assertEquals(1, sync.removeDeleted(channelId)) // checks 30, 40: 40 is gone
        assertEquals(40L, state.deletionCursor(channelId))
        assertEquals(listOf(10L, 20L, 30L, 50L), store.messageIds())

        assertEquals(0, sync.removeDeleted(channelId)) // checks 50: short window, so wrap
        assertEquals(0L, state.deletionCursor(channelId))
    }

    @Test
    fun aWindowThatEndsExactlyOnTheLastFileNeedsOneMoreRefreshToWrap() = runBlocking {
        for (id in listOf(10L, 20L)) {
            store.files += stored(messageId = id)
            channel.add(document(id))
        }
        val sync = sync(window = 2)

        sync.removeDeleted(channelId)
        assertEquals(20L, state.deletionCursor(channelId))
        sync.removeDeleted(channelId) // empty window
        assertEquals(0L, state.deletionCursor(channelId))
    }

    @Test
    fun theDeletionCheckOnlyLooksAtTheGivenChannel() = runBlocking {
        store.files += stored(messageId = 10, channel = channelId)
        store.files += stored(messageId = 10, channel = -2002L) // other channel, message not in our fake
        channel.add(document(10))

        assertEquals(0, sync().removeDeleted(channelId))
        assertEquals(2, store.files.size)
    }

    @Test
    fun olderMediaRowsPickUpThePreviewTelegramGenerated() = runBlocking {
        store.files += stored(messageId = 7, category = FileCategory.IMAGES, name = "a.jpg")
        channel.add(photo(7, sizes = listOf(Triple(90, 51, "small"), Triple(320, 180, "medium"), Triple(800, 450, "large"), Triple(1280, 720, "big"))))

        sync().removeDeleted(channelId)

        // The smallest size that is at least 800 px wide.
        assertEquals("large", store.files.single().thumbFileId)
    }

    @Test
    fun rowsThatAlreadyHaveAPreviewAreLeftAlone() = runBlocking {
        store.files += stored(messageId = 7, category = FileCategory.IMAGES, thumb = "mine")
        channel.add(photo(7, sizes = listOf(Triple(320, 180, "other"))))

        sync().removeDeleted(channelId)

        assertEquals("mine", store.files.single().thumbFileId)
    }

    // ---- messageToFile / parseTaken ----------------------------------------

    @Test
    fun aDocumentMessageBecomesAFileRow() {
        val file = messageToFile(document(42, name = "report.pdf", mime = "application/pdf", size = 2048), channelId, FileCategory.PDFS)!!
        assertEquals("report.pdf", file.fileName)
        assertEquals("application/pdf", file.mimeType)
        assertEquals(2048L, file.fileSize)
        assertEquals(42L, file.messageId)
        assertEquals(channelId, file.channelId)
        assertEquals("remote-42", file.fileId)
        assertEquals(FileStatus.UPLOADED, file.status)
        assertNull(file.contentHash)
    }

    @Test
    fun aDocumentWithoutNameOrMimeGetsDefaults() {
        val file = messageToFile(document(9, name = "", mime = ""), channelId, FileCategory.OTHER)!!
        assertEquals("file_9", file.fileName)
        assertEquals("application/octet-stream", file.mimeType)
    }

    @Test
    fun aPhotoCaptionCarriesTheNameAndTheTakenDate() {
        val msg = photo(5, sizes = listOf(Triple(800, 600, "p")), caption = "IMG_0001.jpg\nTaken: 2024-05-17 10:30:00 +0000")
        val file = messageToFile(msg, channelId, FileCategory.IMAGES)!!
        assertEquals("IMG_0001.jpg", file.fileName)
        assertEquals("image/jpeg", file.mimeType)
        assertNotNull(file.takenAt)
        assertEquals(1715941800000L, file.takenAt!!.time)
    }

    @Test
    fun aPhotoWithNoCaptionIsNamedAfterItsMessage() {
        val file = messageToFile(photo(5, sizes = listOf(Triple(800, 600, "p"))), channelId, FileCategory.IMAGES)!!
        assertEquals("photo_5.jpg", file.fileName)
        assertNull(file.takenAt)
    }

    @Test
    fun aCaptionThatIsOnlyTheTakenLineDoesNotBecomeTheFileName() {
        val msg = photo(5, sizes = listOf(Triple(800, 600, "p")), caption = "Taken: 2024-05-17 10:30:00 +0000")
        val file = messageToFile(msg, channelId, FileCategory.IMAGES)!!
        assertEquals("photo_5.jpg", file.fileName)
        assertNotNull(file.takenAt)
    }

    @Test
    fun textAndEmptyMessagesAreNotFiles() {
        assertNull(messageToFile(text(1), channelId, FileCategory.OTHER))
        assertNull(messageToFile(TdApi.Message().also { it.id = 2 }, channelId, FileCategory.OTHER))
        assertNull(messageToFile(TdApi.Message().also { it.id = 3; it.content = TdApi.MessageDocument() }, channelId, FileCategory.OTHER))
    }

    @Test
    fun malformedTakenLinesAreIgnored() {
        assertNull(parseTaken("Taken: yesterday"))
        assertNull(parseTaken("Shot: 2024-05-17 10:30:00 +0000"))
        assertNotNull(parseTaken("Taken: 2024-05-17 10:30:00 +0000"))
    }

    // ---- fakes and builders -------------------------------------------------

    private fun remoteFile(id: Long, size: Long = 100, remote: String = "remote-$id") = TdApi.File().also { f ->
        f.id = id.toInt()
        f.size = size
        f.remote = TdApi.RemoteFile().also { it.id = remote }
    }

    private fun document(
        id: Long,
        name: String = "doc-$id.pdf",
        mime: String = "application/pdf",
        size: Long = 100,
        caption: String = "",
    ) = TdApi.Message().also { m ->
        m.id = id
        m.date = 1_700_000_000 + id.toInt()
        m.content = TdApi.MessageDocument().also { c ->
            c.document = TdApi.Document().also { d ->
                d.fileName = name
                d.mimeType = mime
                d.document = remoteFile(id, size)
            }
            c.caption = TdApi.FormattedText(caption, emptyArray<TdApi.TextEntity>())
        }
    }

    /** [sizes] are (width, height, remote id); a bigger picture has a bigger area. */
    private fun photo(id: Long, sizes: List<Triple<Int, Int, String>>, caption: String = "") = TdApi.Message().also { m ->
        m.id = id
        m.date = 1_700_000_000
        m.content = TdApi.MessagePhoto().also { c ->
            c.photo = TdApi.Photo().also { p ->
                p.sizes = sizes.mapIndexed { i, (w, h, remote) ->
                    TdApi.PhotoSize().also { s ->
                        s.width = w
                        s.height = h
                        s.photo = remoteFile(id * 100 + i, remote = remote)
                    }
                }.toTypedArray()
            }
            c.caption = TdApi.FormattedText(caption, emptyArray<TdApi.TextEntity>())
        }
    }

    private fun text(id: Long) = TdApi.Message().also { m ->
        m.id = id
        m.date = 1_700_000_000
        m.content = TdApi.MessageText()
    }

    private fun stored(
        messageId: Long,
        channel: Long = channelId,
        category: FileCategory = FileCategory.PDFS,
        name: String = "stored-$messageId.pdf",
        hash: String? = null,
        thumb: String? = null,
    ) = TelegramFile(
        id = store.nextId++,
        fileName = name,
        fileSize = 1,
        mimeType = "application/pdf",
        category = category,
        channelId = channel,
        messageId = messageId,
        thumbFileId = thumb,
        contentHash = hash,
    )

    /** A channel as TDLib answers about it: `getChatHistory` newest first, `getMessages` null for missing ids. */
    private class FakeChannel(td: FakeTdTransport) {
        private val messages = TreeMap<Long, TdApi.Message>()
        var historyRequests = 0
        var failOnHistoryRequest: Int? = null

        fun add(message: TdApi.Message) {
            messages[message.id] = message
        }

        init {
            td.on(TdApi.GetChatHistory::class.java) { request ->
                historyRequests++
                if (historyRequests == failOnHistoryRequest) throw TdError(500, "Internal error")
                val upTo = if (request.fromMessageId == 0L) Long.MAX_VALUE else request.fromMessageId
                val page = messages.values.filter { it.id <= upTo }.sortedByDescending { it.id }.take(request.limit)
                TdApi.Messages().also { it.totalCount = page.size; it.messages = page.toTypedArray() }
            }
            td.on(TdApi.GetMessages::class.java) { request ->
                val found = arrayOfNulls<TdApi.Message>(request.messageIds.size)
                request.messageIds.forEachIndexed { i, id -> found[i] = messages[id] }
                TdApi.Messages().also { it.totalCount = found.size; it.messages = found }
            }
        }
    }

    private class InMemoryStore : SyncStore {
        val files = ArrayList<TelegramFile>()
        var nextId = 1L

        fun messageIds(): List<Long> = files.map { it.messageId }.sorted()

        override suspend fun filesInChannelAfter(channelId: Long, afterMessageId: Long, limit: Int) =
            files.filter { it.channelId == channelId && it.messageId > afterMessageId }.sortedBy { it.messageId }.take(limit)

        override suspend fun deleteFiles(files: List<TelegramFile>) {
            val ids = files.map { it.id }.toSet()
            this.files.removeAll { it.id in ids }
        }

        override suspend fun setThumb(id: Long, thumbId: String?, mini: String?) {
            val i = files.indexOfFirst { it.id == id }
            if (i >= 0) files[i] = files[i].copy(thumbFileId = thumbId, miniThumb = mini)
        }

        override suspend fun countInChannel(channelId: Long) = files.count { it.channelId == channelId }

        override suspend fun existingMessageIds(channelId: Long, ids: List<Long>) =
            files.filter { it.channelId == channelId && it.messageId in ids }.map { it.messageId }

        override suspend fun existingHashes(hashes: List<String>) =
            files.mapNotNull { it.contentHash }.filter { it in hashes }

        override suspend fun insertAll(files: List<TelegramFile>) {
            for (f in files) this.files += if (f.id == 0L) f.copy(id = nextId++) else f
        }
    }

    private class InMemoryState : SyncState {
        private val newest = HashMap<Long, Long>()
        private val cursor = HashMap<Long, Long>()
        override fun newestSynced(channelId: Long) = newest[channelId] ?: 0L
        override fun setNewestSynced(channelId: Long, messageId: Long) { newest[channelId] = messageId }
        override fun deletionCursor(channelId: Long) = cursor[channelId] ?: 0L
        override fun setDeletionCursor(channelId: Long, messageId: Long) { cursor[channelId] = messageId }
    }
}
