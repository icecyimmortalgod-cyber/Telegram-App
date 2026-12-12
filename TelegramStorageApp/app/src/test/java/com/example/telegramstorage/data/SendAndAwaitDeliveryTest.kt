package com.example.telegramstorage.data

import com.example.telegramstorage.api.FakeTdTransport
import com.example.telegramstorage.api.TD_ERROR_WIFI_LOST
import com.example.telegramstorage.api.TdError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.drinkless.tdlib.TdApi
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Collections

class SendAndAwaitDeliveryTest {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val td = FakeTdTransport()

    @After
    fun tearDown() {
        scope.cancel()
    }

    private val doc = TdApi.InputMessageDocument().also {
        it.caption = TdApi.FormattedText("x", emptyArray<TdApi.TextEntity>())
    }

    /** Provisional message TDLib returns from sendMessage: temp id [id], uploading file [fileId]. */
    private fun provisional(id: Long, fileId: Int = 7) = TdApi.Message().also { m ->
        m.id = id
        m.content = TdApi.MessageDocument().also { c ->
            c.document = TdApi.Document().also { d -> d.document = TdApi.File().also { f -> f.id = fileId } }
        }
    }

    private fun succeeded(oldId: Long, newId: Long) = TdApi.UpdateMessageSendSucceeded().also { u ->
        u.oldMessageId = oldId
        u.message = TdApi.Message().also { m -> m.id = newId }
    }

    private fun failed(oldId: Long, code: Int, message: String) = TdApi.UpdateMessageSendFailed().also { u ->
        u.oldMessageId = oldId
        u.error = TdApi.Error(code, message)
    }

    private val sendMessage = TdApi.SendMessage::class.java

    /** Polls [cond]; a timeout fails the test. */
    private suspend fun waitUntil(cond: () -> Boolean) = withTimeout(5_000) {
        while (!cond()) delay(2)
    }

    @Test
    fun returnsTheFinalMessageThatReplacesTheProvisionalOne() = runBlocking {
        td.respond(sendMessage, provisional(100))
        val result = scope.async { td.sendAndAwaitDelivery(scope, 55L, doc, 10L) }

        waitUntil { td.requestsOfType<TdApi.SendMessage>().isNotEmpty() }
        td.emitUpdate(succeeded(oldId = 100, newId = 9001))

        assertEquals(9001L, result.await().id)
        val sent = td.requestsOfType<TdApi.SendMessage>().single()
        assertEquals(55L, sent.chatId)
        assertSame(doc, sent.inputMessageContent)
    }

    @Test
    fun aSuccessThatArrivesBeforeTheSendMessageResponseIsNotMissed() = runBlocking {
        // TDLib may deliver the update before (or right after) the response. We subscribe first and buffer.
        td.on(sendMessage) {
            td.emitUpdate(succeeded(oldId = 100, newId = 9001))
            provisional(100)
        }
        val message = td.sendAndAwaitDelivery(scope, 55L, doc, 10L)
        assertEquals(9001L, message.id)
    }

    @Test
    fun updatesForOtherMessagesAreIgnored() = runBlocking {
        td.on(sendMessage) {
            td.emitUpdate(succeeded(oldId = 999, newId = 1))
            td.emitUpdate(succeeded(oldId = 100, newId = 2))
            provisional(100)
        }
        assertEquals(2L, td.sendAndAwaitDelivery(scope, 55L, doc, 10L).id)
    }

    @Test
    fun aSendFailureBecomesATdErrorWithTelegramsCodeAndText() = runBlocking {
        td.on(sendMessage) {
            td.emitUpdate(failed(100L, 400, "FILE_PARTS_INVALID"))
            provisional(100)
        }
        try {
            td.sendAndAwaitDelivery(scope, 55L, doc, 10L)
            fail("expected TdError")
        } catch (e: TdError) {
            assertEquals(400, e.code)
            assertEquals("FILE_PARTS_INVALID", e.errorMessage)
        }
    }

    @Test
    fun aFloodWaitFailureKeepsItsRetryDelay() = runBlocking {
        td.on(sendMessage) {
            td.emitUpdate(failed(100L, 429, "Too Many Requests: retry after 12"))
            provisional(100)
        }
        try {
            td.sendAndAwaitDelivery(scope, 55L, doc, 10L)
            fail("expected TdError")
        } catch (e: TdError) {
            assertTrue(e.isFloodWait)
            assertEquals(12, e.retryAfterSeconds)
        }
    }

    @Test
    fun aSuccessWithoutAMessageIsAnError() = runBlocking {
        td.on(sendMessage) {
            td.emitUpdate(TdApi.UpdateMessageSendSucceeded().also { it.oldMessageId = 100L }) // carries no message
            provisional(100)
        }
        try {
            td.sendAndAwaitDelivery(scope, 55L, doc, 10L)
            fail("expected TdError")
        } catch (e: TdError) {
            assertTrue(e.errorMessage.contains("had no message"))
        }
    }

    @Test
    fun aSendMessageResponseWithoutAnIdIsAnErrorAndNothingIsDeleted() = runBlocking {
        td.respond(sendMessage, TdApi.Message()) // id 0 = no id
        try {
            td.sendAndAwaitDelivery(scope, 55L, doc, 10L)
            fail("expected TdError")
        } catch (e: TdError) {
            assertTrue(e.errorMessage.contains("no message id"))
        }
        assertTrue(td.requestsOfType<TdApi.DeleteMessages>().isEmpty())
    }

    @Test
    fun aRejectedSendMessagePropagatesTheTdError() = runBlocking {
        td.fail(sendMessage, TdError(403, "CHAT_WRITE_FORBIDDEN"))
        try {
            td.sendAndAwaitDelivery(scope, 55L, doc, 10L)
            fail("expected TdError")
        } catch (e: TdError) {
            assertEquals(403, e.code)
        }
    }

    @Test
    fun cancellingDeletesTheProvisionalMessageSoARetryCannotPostItTwice() = runBlocking {
        td.respond(sendMessage, provisional(100))
        val result = scope.async { td.sendAndAwaitDelivery(scope, 55L, doc, 10L) }
        waitUntil { td.requestsOfType<TdApi.SendMessage>().isNotEmpty() }
        delay(20) // let it reach awaitSent

        result.cancel()
        try {
            result.await()
            fail("expected cancellation")
        } catch (e: CancellationException) {
            // expected
        }

        waitUntil { td.requestsOfType<TdApi.DeleteMessages>().isNotEmpty() }
        val delete = td.requestsOfType<TdApi.DeleteMessages>().single()
        assertEquals(55L, delete.chatId)
        assertArrayEquals(longArrayOf(100L), delete.messageIds)
        assertTrue(delete.revoke)
    }

    @Test
    fun anAbortSignalDeletesTheMessageAndFailsWithTheWifiLostCode() = runBlocking {
        td.respond(sendMessage, provisional(100))
        val abort = MutableSharedFlow<String>(extraBufferCapacity = 1)
        val result = scope.async { td.sendAndAwaitDelivery(scope, 55L, doc, 10L, abortSignal = abort) }
        waitUntil { td.requestsOfType<TdApi.SendMessage>().isNotEmpty() }

        // Keep signalling until the watcher has subscribed (it starts right after the response).
        try {
            withTimeout(5_000) {
                while (result.isActive) {
                    abort.tryEmit("Upload stopped because Wi-Fi was lost.")
                    delay(5)
                }
            }
            result.await()
            fail("expected TdError")
        } catch (e: TdError) {
            assertEquals(TD_ERROR_WIFI_LOST, e.code)
            assertEquals("Upload stopped because Wi-Fi was lost.", e.errorMessage)
        }
        assertArrayEquals(longArrayOf(100L), td.requestsOfType<TdApi.DeleteMessages>().first().messageIds)
    }

    @Test
    fun progressIsReportedAsAPercentageOfTheRightFileOnly() = runBlocking {
        td.respond(sendMessage, provisional(100, fileId = 7))
        val percents = Collections.synchronizedList(ArrayList<Int>())
        val result = scope.async {
            td.sendAndAwaitDelivery(scope, 55L, doc, localSize = 200L, onProgress = { percents += it })
        }
        waitUntil { td.requestsOfType<TdApi.SendMessage>().isNotEmpty() }

        // The file id is learned from the response; keep emitting until the first percentage shows up.
        withTimeout(5_000) {
            while (percents.isEmpty()) {
                td.emitUpdate(fileUpdate(id = 8, uploaded = 200, size = 200)) // someone else's file
                td.emitUpdate(fileUpdate(id = 7, uploaded = 50, size = 0))    // size unknown -> use localSize
                delay(5)
            }
        }
        // File 8 (100% done) would have shown up as 100; file 7 at 50 of localSize 200 is 25.
        val before = percents.toList()
        assertTrue("only file 7 reports, as 25%: $before", before.isNotEmpty() && before.all { it == 25 })

        td.emitUpdate(fileUpdate(id = 7, uploaded = 900, size = 200))         // overshoot is clamped
        td.emitUpdate(succeeded(100, 9001))
        result.await()
        waitUntil { percents.contains(100) }
        assertTrue(percents.all { it in 0..100 })
    }

    private fun fileUpdate(id: Int, uploaded: Long, size: Long) = TdApi.UpdateFile().also { u ->
        u.file = TdApi.File().also { f ->
            f.id = id
            f.size = size
            f.remote = TdApi.RemoteFile().also { r -> r.uploadedSize = uploaded }
        }
    }

    @Test
    fun awaitSentFailsCleanlyIfTheChannelClosesWithoutAnAnswer() = runBlocking {
        val events = Channel<SendEvent>(Channel.UNLIMITED)
        events.close()
        try {
            awaitSent(events, 100L)
            fail("expected TdError")
        } catch (e: TdError) {
            assertTrue(e.errorMessage.contains("cancelled before Telegram confirmed"))
        }
    }

    @Test
    fun awaitSentReturnsDeliveredMessageIfSucceededBufferedBehindAbort() = runBlocking {
        val events = Channel<SendEvent>(Channel.UNLIMITED)
        events.trySend(SendEvent.Aborted(100L, TdError(TD_ERROR_WIFI_LOST, "Wi-Fi lost")))
        events.trySend(SendEvent.Succeeded(100L, TdApi.Message().also { it.id = 9001L }))

        val msg = awaitSent(events, 100L)
        assertEquals(9001L, msg.id)
    }

    @Test
    fun abortErrorsPropagateCustomErrorCode() = runBlocking {
        td.respond(sendMessage, provisional(100))
        val abort = MutableSharedFlow<TdError>(extraBufferCapacity = 1)
        val result = scope.async { td.sendAndAwaitDelivery(scope, 55L, doc, 10L, abortErrors = abort) }
        waitUntil { td.requestsOfType<TdApi.SendMessage>().isNotEmpty() }

        try {
            withTimeout(5_000) {
                while (result.isActive) {
                    abort.tryEmit(TdError(com.example.telegramstorage.api.TD_ERROR_CHARGING_LOST, "Charging lost"))
                    delay(5)
                }
            }
            result.await()
            fail("expected TdError")
        } catch (e: TdError) {
            assertEquals(com.example.telegramstorage.api.TD_ERROR_CHARGING_LOST, e.code)
        }
    }
}
