package com.example.telegramstorage.data

import com.example.telegramstorage.api.FakeTdTransport
import com.example.telegramstorage.api.TdError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.drinkless.tdlib.TdApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class DownloadAndAwaitTest {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val td = FakeTdTransport()

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun tdFile(
        id: Int,
        size: Long = 1000L,
        downloaded: Long = 0L,
        active: Boolean = true,
        completed: Boolean = false,
        path: String = "/tmp/f_$id",
    ): TdApi.File = TdApi.File().also { f ->
        f.id = id
        f.size = size
        f.expectedSize = size
        f.local = TdApi.LocalFile().also { l ->
            l.downloadedSize = downloaded
            l.isDownloadingActive = active
            l.isDownloadingCompleted = completed
            l.path = path
        }
    }

    private fun updateFor(file: TdApi.File) = TdApi.UpdateFile().also { it.file = file }

    private suspend fun waitUntil(cond: () -> Boolean) = withTimeout(5_000) {
        while (!cond()) delay(2)
    }

    @Test
    fun returnsImmediatelyWhenAlreadyCompletedInDownloadResponse() = runBlocking {
        val completed = tdFile(id = 7, size = 500, downloaded = 500, active = false, completed = true)
        td.respond(TdApi.DownloadFile::class.java, completed)

        val percents = Collections.synchronizedList(ArrayList<Int>())
        val result = td.downloadAndAwait(7, onProgress = { percents += it })

        assertEquals(7, result.id)
        assertTrue(result.local.isDownloadingCompleted)
        assertEquals(listOf(100), percents)
        assertTrue(td.requestsOfType<TdApi.GetFile>().isEmpty())
    }

    @Test
    fun tracksClampedProgressAndCompletesOnUpdateFile() = runBlocking {
        td.respond(TdApi.DownloadFile::class.java, tdFile(id = 9, size = 0, downloaded = 0, active = true))
        val percents = Collections.synchronizedList(ArrayList<Int>())

        val job = scope.async {
            td.downloadAndAwait(9, fallbackSize = 200L, onProgress = { percents += it }, pollMs = 5_000L)
        }
        waitUntil { td.requestsOfType<TdApi.DownloadFile>().isNotEmpty() }
        delay(20)

        td.emitUpdate(updateFor(tdFile(id = 99, size = 200, downloaded = 200, completed = true))) // wrong file
        td.emitUpdate(updateFor(tdFile(id = 9, size = 0, downloaded = 50, active = true)))        // 25%
        td.emitUpdate(updateFor(tdFile(id = 9, size = 0, downloaded = 50, active = true)))        // duplicate 25%
        td.emitUpdate(updateFor(tdFile(id = 9, size = 0, downloaded = 400, active = true)))       // clamped 100%
        td.emitUpdate(updateFor(tdFile(id = 9, size = 200, downloaded = 200, active = false, completed = true)))

        val file = job.await()
        assertEquals(9, file.id)
        assertTrue(percents.contains(25))
        assertTrue(percents.contains(100))
        assertTrue(percents.all { it in 0..100 })
        // Duplicate 25% should not be emitted consecutively.
        for (i in 1 until percents.size) {
            assertTrue("adjacent duplicates in $percents", percents[i] != percents[i - 1])
        }
    }

    @Test
    fun catchesDroppedCompletionUpdateViaGetFilePoll() = runBlocking {
        td.respond(TdApi.DownloadFile::class.java, tdFile(id = 12, downloaded = 100, active = true))
        td.respond(TdApi.GetFile::class.java, tdFile(id = 12, downloaded = 1000, active = false, completed = true))

        val file = td.downloadAndAwait(12, pollMs = 20L)

        assertTrue(file.local.isDownloadingCompleted)
        assertTrue(td.requestsOfType<TdApi.GetFile>().isNotEmpty())
    }

    @Test
    fun toleratesOneInactiveReadingThenCompletes() = runBlocking {
        td.respond(TdApi.DownloadFile::class.java, tdFile(id = 15, downloaded = 0, active = false, completed = false))
        val polls = AtomicInteger(0)
        td.on(TdApi.GetFile::class.java) {
            if (polls.incrementAndGet() == 1) {
                tdFile(id = 15, downloaded = 500, active = true, completed = false)
            } else {
                tdFile(id = 15, downloaded = 1000, active = false, completed = true)
            }
        }

        val file = td.downloadAndAwait(15, pollMs = 20L)
        assertTrue(file.local.isDownloadingCompleted)
        assertEquals(2, polls.get())
    }

    @Test
    fun throwsTdErrorAndCancelsAfterTwoConsecutiveInactiveReadings() = runBlocking {
        td.respond(TdApi.DownloadFile::class.java, tdFile(id = 18, downloaded = 100, active = false, completed = false))
        td.respond(TdApi.GetFile::class.java, tdFile(id = 18, downloaded = 100, active = false, completed = false))
        td.respond(TdApi.CancelDownloadFile::class.java, TdApi.Ok())

        try {
            td.downloadAndAwait(18, pollMs = 20L)
            fail("expected TdError when download stops")
        } catch (e: TdError) {
            assertTrue(e.errorMessage.contains("stopped"))
        }

        val cancels = td.requestsOfType<TdApi.CancelDownloadFile>()
        assertEquals(1, cancels.size)
        assertEquals(18, cancels.single().fileId)
    }

    @Test
    fun throwsTdErrorAndCancelsWhenDownloadStallsWithNoProgress() = runBlocking {
        val nowNanos = AtomicLong(1_000_000_000L)
        td.respond(TdApi.DownloadFile::class.java, tdFile(id = 21, downloaded = 100, active = true))
        td.on(TdApi.GetFile::class.java) {
            nowNanos.addAndGet(50_000_000L) // advance 50 ms with no byte progress
            tdFile(id = 21, downloaded = 100, active = true)
        }
        td.respond(TdApi.CancelDownloadFile::class.java, TdApi.Ok())

        try {
            td.downloadAndAwait(21, pollMs = 15L, stallTimeoutMs = 40L, clockNanos = { nowNanos.get() })
            fail("expected TdError on stall")
        } catch (e: TdError) {
            assertTrue(e.errorMessage.contains("stalled"))
        }

        val cancels = td.requestsOfType<TdApi.CancelDownloadFile>()
        assertEquals(1, cancels.size)
        assertEquals(21, cancels.single().fileId)
    }

    @Test
    fun cancellingCallerSendsCancelDownloadFileToTdlib() = runBlocking {
        td.respond(TdApi.DownloadFile::class.java, tdFile(id = 33, downloaded = 0, active = true))
        td.respond(TdApi.CancelDownloadFile::class.java, TdApi.Ok())

        val job = scope.async { td.downloadAndAwait(33, pollMs = 5_000L) }
        waitUntil { td.requestsOfType<TdApi.DownloadFile>().isNotEmpty() }
        delay(20)

        job.cancel()
        try {
            job.await()
            fail("expected CancellationException")
        } catch (_: CancellationException) {
            // expected
        }

        waitUntil { td.requestsOfType<TdApi.CancelDownloadFile>().isNotEmpty() }
        val cancel = td.requestsOfType<TdApi.CancelDownloadFile>().single()
        assertEquals(33, cancel.fileId)
        assertEquals(false, cancel.onlyIfPending)
    }
}
