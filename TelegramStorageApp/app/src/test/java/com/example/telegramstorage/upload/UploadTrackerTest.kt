package com.example.telegramstorage.upload

import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.FileStatus
import com.example.telegramstorage.data.PendingUpload
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class UploadTrackerTest {
    private var now = 0L

    @Before
    fun setUp() {
        UploadTracker.finishRun()
        UploadTracker.clearDone()
        now = 0L
        UploadTracker.clock = { now }
    }

    @After
    fun tearDown() {
        UploadTracker.finishRun()
        UploadTracker.clearDone()
    }

    private fun upload(id: Long, size: Long) =
        PendingUpload(id = id, uri = "content://x/$id", category = FileCategory.VIDEOS, displayName = "f$id.mp4", size = size)

    @Test
    fun speedAndTimeLeftComeFromTheLastSeconds() {
        UploadTracker.preparing(upload(1, 10_000_000))
        UploadTracker.sending(1)
        now = 1_000
        UploadTracker.progress(1, 10)
        val item = UploadTracker.items.value.single()
        assertEquals(1_000_000L, item.speedBps)
        assertEquals(9L, item.etaSeconds)
        assertEquals(10, item.percent)
    }

    @Test
    fun severalFilesAreCombinedIntoOnePercent() {
        UploadTracker.preparing(upload(1, 10_000_000))
        UploadTracker.preparing(upload(2, 30_000_000))
        UploadTracker.sending(1)
        UploadTracker.sending(2)
        now = 1_000
        UploadTracker.progress(1, 50) // 5 MB of 10
        UploadTracker.progress(2, 10) // 3 MB of 30
        val s = UploadTracker.state.value!!
        assertEquals(20, s.percent) // 8 of 40 MB
        assertEquals(2, s.activeCount)
        assertEquals(UploadTracker.Step.SENDING, s.step)
        assertEquals(8_000_000L, s.speedBps) // 5 MB/s + 3 MB/s
    }

    @Test
    fun savedFilesStayListedUntilCleared() {
        UploadTracker.preparing(upload(1, 1_000))
        UploadTracker.sending(1)
        UploadTracker.saved(1)
        assertEquals(UploadTracker.Step.SAVED, UploadTracker.state.value!!.step)
        UploadTracker.finishRun()
        assertNull(UploadTracker.state.value)
        assertEquals(UploadTracker.Step.SAVED, UploadTracker.items.value.single().step)
        UploadTracker.clearDone()
        assertEquals(0, UploadTracker.items.value.size)
    }

    @Test
    fun aDroppedFileLeavesTheRun() {
        UploadTracker.preparing(upload(1, 1_000))
        UploadTracker.preparing(upload(2, 1_000))
        UploadTracker.drop(1)
        assertEquals(listOf(2L), UploadTracker.items.value.map { it.id })
        assertEquals(1, UploadTracker.state.value!!.activeCount)
    }

    @Test
    fun anUnknownSizeStillShowsThePercentOfTheLeadFile() {
        UploadTracker.preparing(upload(1, -1))
        UploadTracker.sending(1)
        now = 2_000
        UploadTracker.progress(1, 40)
        val snap = UploadTracker.state.value!!
        assertEquals(40, snap.percent)
        assertEquals(0L, snap.speedBps)
        assertEquals(-1L, snap.etaSeconds)
    }
}
