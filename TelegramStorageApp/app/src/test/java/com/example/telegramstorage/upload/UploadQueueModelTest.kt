package com.example.telegramstorage.upload

import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.FileStatus
import com.example.telegramstorage.data.PendingUpload
import com.example.telegramstorage.upload.UploadQueueModel.State
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class UploadQueueModelTest {
    @Before
    fun setUp() {
        UploadTracker.finishRun()
        UploadTracker.clearDone()
        UploadTracker.clock = { 0L }
    }

    @After
    fun tearDown() {
        UploadTracker.finishRun()
        UploadTracker.clearDone()
    }

    private fun row(id: Long, size: Long, status: FileStatus = FileStatus.QUEUED, error: String? = null) = PendingUpload(
        id = id, uri = "content://x/$id", category = FileCategory.IMAGES, displayName = "f$id.jpg",
        size = size, status = status, error = error,
    )

    @Test
    fun waitingFilesGetTheirPlaceInTheQueue() {
        val m = UploadQueueModel.build(listOf(row(1, 100), row(2, 100), row(3, 100)), emptyList(), emptyList())
        assertEquals(listOf(1, 2, 3), m.waiting.map { it.position })
        assertTrue(m.uploading.isEmpty())
    }

    @Test
    fun aRunningFileCarriesItsProgress() {
        UploadTracker.preparing(row(1, 10_000_000))
        UploadTracker.sending(1)
        UploadTracker.progress(1, 30)
        val m = UploadQueueModel.build(
            listOf(row(1, 10_000_000, FileStatus.UPLOADING), row(2, 10_000_000)),
            emptyList(),
            UploadTracker.items.value,
        )
        assertEquals(State.UPLOADING, m.uploading.single().state)
        assertEquals(30, m.uploading.single().percent)
        assertEquals(State.WAITING, m.waiting.single().state)
        // 3 MB of 20 MB over both files
        assertEquals(15, m.summary.percent)
        assertEquals(2, m.summary.totalFiles)
    }

    @Test
    fun aClaimedFileThatIsNotReportedYetIsStarting() {
        val m = UploadQueueModel.build(listOf(row(1, 100, FileStatus.UPLOADING)), emptyList(), emptyList())
        assertEquals(State.STARTING, m.uploading.single().state)
    }

    @Test
    fun savedFilesCountTowardsTheBatch() {
        UploadTracker.preparing(row(1, 1_000))
        UploadTracker.sending(1)
        UploadTracker.saved(1)
        val m = UploadQueueModel.build(listOf(row(2, 3_000)), emptyList(), UploadTracker.items.value)
        assertEquals(State.DONE, m.done.single().state)
        assertEquals(1, m.summary.doneFiles)
        assertEquals(2, m.summary.totalFiles)
        assertEquals(25, m.summary.percent) // 1 KB of 4 KB
    }

    @Test
    fun failedFilesAreListedWithTheirError() {
        val m = UploadQueueModel.build(emptyList(), listOf(row(1, 100, FileStatus.FAILED, "too large")), emptyList())
        assertEquals("too large", m.failed.single().error)
        assertEquals(-1, m.summary.percent)
        assertTrue(!m.isEmpty)
    }

    @Test
    fun nothingQueuedGivesAnEmptyModel() {
        val m = UploadQueueModel.build(emptyList(), emptyList(), emptyList())
        assertTrue(m.isEmpty)
        assertEquals(-1, m.summary.percent)
    }
}
