package com.example.telegramstorage.upload

import com.example.telegramstorage.api.TD_ERROR_WIFI_LOST
import com.example.telegramstorage.api.TdError
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.FileStatus
import com.example.telegramstorage.data.PendingUpload
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** The queue loop of the upload worker: what happens to each file, and when the run stops. */
class UploadDrainTest {

    private val queue = FakeJobs()
    private val uploaded = ArrayList<String>() // names, one entry per attempt
    private var wifi = true
    private val started = ArrayList<String>()

    /** [behaviour] decides what the attempt for a file does; by default it succeeds. */
    private fun drain(behaviour: suspend (PendingUpload, attempt: Int) -> Unit = { _, _ -> }): UploadDrain {
        val attempts = HashMap<String, Int>()
        return UploadDrain(
            jobs = queue,
            canUpload = { wifi },
            upload = { item ->
                val n = (attempts[item.displayName] ?: 0) + 1
                attempts[item.displayName] = n
                uploaded += item.displayName
                behaviour(item, n)
            },
            onStart = { started += it.displayName },
            backoffMs = { 0L }, // no real waiting in tests
        )
    }

    private fun pausingDrain(online: () -> Boolean, error: () -> Exception): UploadDrain {
        val rule = UploadPauseRule(online)
        return UploadDrain(
            jobs = queue,
            canUpload = { true },
            upload = { item -> uploaded += item.displayName; throw error() },
            backoffMs = { 0L },
            shouldPause = { item, e -> rule.shouldPause(item.id, e) },
        )
    }

    @Test
    fun aConnectionErrorKeepsTheFileQueuedAndStopsTheRun() = runBlocking {
        queue.add("a", "b")

        val result = pausingDrain({ true }) { TdError(500, "Request aborted") }.run()

        assertEquals(DrainResult.RetryLater, result)
        assertEquals(FileStatus.QUEUED, queue.status("a"))
        assertEquals(FileStatus.QUEUED, queue.status("b"))
        assertTrue("b" !in uploaded)
    }

    @Test
    fun anyErrorWhileOfflineKeepsTheFileQueued() = runBlocking {
        queue.add("a")

        val result = pausingDrain({ false }) { IOException("read failed") }.run()

        assertEquals(DrainResult.RetryLater, result)
        assertEquals(FileStatus.QUEUED, queue.status("a"))
    }

    @Test
    fun aFileThatAlwaysDropsTheConnectionIsMarkedFailedAfterAFewPauses() = runBlocking {
        queue.add("a")
        val drain = pausingDrain({ true }) { TdError(500, "Request aborted") }

        repeat(UploadPauseRule.MAX_PAUSES) { assertEquals(DrainResult.RetryLater, drain.run()) }

        assertEquals(DrainResult.Finished(1), drain.run())
        assertEquals(FileStatus.FAILED, queue.status("a"))
    }

    @Test
    fun uploadsEveryQueuedFileInOrderAndRemovesThem() = runBlocking {
        queue.add("a", "b", "c")

        val result = drain().run()

        assertEquals(DrainResult.Finished(0), result)
        assertEquals(listOf("a", "b", "c"), uploaded)
        assertEquals(listOf("a", "b", "c"), started)
        assertTrue(queue.items.isEmpty())
    }

    @Test
    fun anEmptyQueueFinishesAtOnce() = runBlocking {
        assertEquals(DrainResult.Finished(0), drain().run())
        assertTrue(uploaded.isEmpty())
    }

    @Test
    fun aFileThatCannotBeUploadedIsMarkedFailedAndTheNextOneStillRuns() = runBlocking {
        queue.add("a", "bad", "c")

        val result = drain { item, _ ->
            if (item.displayName == "bad") throw TdError(400, "PHOTO_INVALID_DIMENSIONS")
        }.run()

        assertEquals(DrainResult.Finished(1), result)
        assertEquals(listOf("a", "bad", "c"), uploaded) // "bad" was tried once, not retried
        assertEquals(listOf("bad"), queue.items.map { it.displayName })
        assertEquals(FileStatus.FAILED, queue.status("bad"))
        assertEquals("PHOTO_INVALID_DIMENSIONS", queue.items.single().error)
    }

    @Test
    fun aTransientErrorIsRetriedAndTheFileIsCompletedWhenALaterTrySucceeds() = runBlocking {
        queue.add("a")

        val result = drain { _, attempt -> if (attempt < 3) throw TdError(502, "Bad Gateway") }.run()

        assertEquals(DrainResult.Finished(0), result)
        assertEquals(listOf("a", "a", "a"), uploaded)
        assertTrue(queue.items.isEmpty())
    }

    @Test
    fun aTransientErrorThatKeepsHappeningFailsTheFileAfterTheMaximumNumberOfTries() = runBlocking {
        queue.add("a", "b")

        val result = drain { item, _ -> if (item.displayName == "a") throw TdError(-1, "Connection closed") }.run()

        assertEquals(DrainResult.Finished(1), result)
        assertEquals(UploadRetryPolicy.MAX_ATTEMPTS, uploaded.count { it == "a" })
        assertEquals(FileStatus.FAILED, queue.status("a"))
        assertEquals("Connection closed", queue.items.single().error)
        assertEquals(1, uploaded.count { it == "b" }) // the run carried on with the next file
    }

    @Test
    fun lostWifiPutsTheFileBackAndStopsTheRun() = runBlocking {
        queue.add("a", "b")

        val result = drain { item, _ -> if (item.displayName == "a") throw TdError(TD_ERROR_WIFI_LOST, "Wi-Fi was lost") }.run()

        assertEquals(DrainResult.RetryLater, result)
        assertEquals(listOf("a"), uploaded) // not retried in this run, "b" never started
        assertEquals(FileStatus.QUEUED, queue.status("a"))
        assertEquals(FileStatus.QUEUED, queue.status("b"))
    }

    @Test
    fun aFloodWaitPutsTheFileBackAndStopsTheRun() = runBlocking {
        queue.add("a", "b")

        val result = drain { _, _ -> throw TdError(429, "Too Many Requests: retry after 30") }.run()

        assertEquals(DrainResult.RetryLater, result)
        assertEquals(listOf("a"), uploaded)
        assertEquals(FileStatus.QUEUED, queue.status("a"))
        assertEquals(FileStatus.QUEUED, queue.status("b"))
    }

    @Test
    fun anyErrorThatNamesARetryDelayCountsAsAFloodWait() = runBlocking {
        queue.add("a")

        val result = drain { _, _ -> throw TdError(420, "FLOOD_WAIT: retry after 5") }.run()

        assertEquals(DrainResult.RetryLater, result)
        assertEquals(FileStatus.QUEUED, queue.status("a"))
    }

    @Test
    fun withoutWifiAtTheStartNothingIsTouched() = runBlocking {
        queue.add("a")
        wifi = false

        assertEquals(DrainResult.RetryLater, drain().run())

        assertTrue(uploaded.isEmpty())
        assertTrue(started.isEmpty())
        assertEquals(FileStatus.QUEUED, queue.status("a")) // never marked as uploading
    }

    @Test
    fun wifiDisappearingBetweenFilesLeavesTheRestQueued() = runBlocking {
        queue.add("a", "b")

        val result = drain { item, _ -> if (item.displayName == "a") wifi = false }.run()

        assertEquals(DrainResult.RetryLater, result)
        assertEquals(listOf("b"), queue.items.map { it.displayName }) // "a" done and removed
        assertEquals(FileStatus.QUEUED, queue.status("b"))
        assertEquals(listOf("a"), uploaded)
    }

    @Test
    fun anUnexpectedErrorFailsTheFileWithItsMessage() = runBlocking {
        queue.add("a", "b")

        val result = drain { item, _ ->
            when (item.displayName) {
                "a" -> throw IOException("disk full")
                else -> throw IllegalStateException()
            }
        }.run()

        assertEquals(DrainResult.Finished(2), result)
        assertEquals("disk full", queue.items.single { it.displayName == "a" }.error)
        assertEquals("IllegalStateException", queue.items.single { it.displayName == "b" }.error) // no message: class name
    }

    @Test
    fun cancellingTheRunPutsTheCurrentFileBackInTheQueueAndKeepsTheOthers() = runBlocking {
        queue.add("a", "b")
        val inUpload = CompletableDeferred<Unit>()

        val run = async {
            drain { _, _ ->
                inUpload.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }.run()
        }
        inUpload.await()
        assertEquals(FileStatus.UPLOADING, queue.status("a"))

        run.cancelAndJoin()

        assertTrue(run.isCancelled)
        assertEquals(FileStatus.QUEUED, queue.status("a")) // stopped, not failed
        assertEquals(FileStatus.QUEUED, queue.status("b"))
        assertEquals(listOf("a"), uploaded)
    }

    @Test
    fun aRunThatIsCancelledByAnExceptionAlsoRequeues() = runBlocking {
        queue.add("a")
        try {
            drain { _, _ -> throw kotlinx.coroutines.CancellationException("stopped") }.run()
            fail("cancellation must not be swallowed")
        } catch (e: kotlinx.coroutines.CancellationException) {
            // expected
        }
        assertEquals(FileStatus.QUEUED, queue.status("a"))
        assertNull(queue.items.single().error)
    }

    /** In-memory copy of the pending_uploads table, with the same status rules as the DAO. */
    @Test
    fun aFileCancelledByTheUserIsDroppedAndTheRunCarriesOn() = runBlocking {
        queue.add("a", "b")

        val result = drain { item, _ -> if (item.displayName == "a") throw UploadCancelledException() }.run()

        assertEquals(DrainResult.Finished(0), result) // cancelled is not a failure
        assertEquals(listOf("a", "b"), uploaded) // "a" was tried once (no retry), "b" still went
        assertTrue(queue.items.isEmpty()) // "a" is gone from the queue, not marked failed
    }

    @Test
    fun lostChargingPutsTheFileBackAndStopsTheRun() = runBlocking {
        queue.add("a", "b")

        val result = drain { item, _ ->
            if (item.displayName == "a") throw TdError(com.example.telegramstorage.api.TD_ERROR_CHARGING_LOST, "Unplugged")
        }.run()

        assertEquals(DrainResult.RetryLater, result)
        assertEquals(listOf("a"), uploaded)
        assertEquals(FileStatus.QUEUED, queue.status("a"))
        assertEquals(FileStatus.QUEUED, queue.status("b"))
    }

    @Test
    fun emptyQueueWithoutWifiFinishesInsteadOfRetrying() = runBlocking {
        wifi = false

        val result = drain().run()

        assertEquals(DrainResult.Finished(0), result)
    }

    @Test
    fun onFinishRunsOnlyOnceAfterTransientRetries() = runBlocking {
        queue.add("a")
        val finishes = ArrayList<Boolean>()
        var attempts = 0
        val d = UploadDrain(
            jobs = queue,
            canUpload = { true },
            upload = {
                attempts++
                if (attempts < 3) throw TdError(502, "Bad Gateway")
            },
            onFinish = { _, ok -> finishes += ok },
            backoffMs = { 0L },
        )

        assertEquals(DrainResult.Finished(0), d.run())
        assertEquals(listOf(true), finishes)
    }

    private class FakeJobs : UploadJobs {
        val items = ArrayList<PendingUpload>()
        private var nextId = 1L

        fun add(vararg names: String) {
            for (n in names) {
                items += PendingUpload(id = nextId++, uri = "content://x/$n", category = FileCategory.IMAGES, displayName = n, size = 1)
            }
        }

        fun status(name: String): FileStatus = items.single { it.displayName == name }.status

        private fun update(item: PendingUpload, status: FileStatus, error: String?) {
            val i = items.indexOfFirst { it.id == item.id }
            items[i] = items[i].copy(status = status, error = error)
        }

        override suspend fun hasQueued(): Boolean = items.any { it.status == FileStatus.QUEUED }
        override suspend fun next() = items.firstOrNull { it.status == FileStatus.QUEUED }
        override suspend fun markUploading(item: PendingUpload) = update(item, FileStatus.UPLOADING, null)
        override suspend fun requeue(item: PendingUpload) = update(item, FileStatus.QUEUED, null)
        override suspend fun markFailed(item: PendingUpload, error: String) = update(item, FileStatus.FAILED, error)
        override suspend fun complete(item: PendingUpload) {
            items.removeAll { it.id == item.id }
        }
    }
}
