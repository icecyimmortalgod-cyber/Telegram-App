package com.example.telegramstorage.api

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Collections

/**
 * Tests the real [TdTransport.sendRequest] coroutine adapter and [TdUpdateRouter]'s update
 * isolation (critical auth & send-result updates must never be evicted by high-volume file or
 * message traffic).
 */
class TdTransportTest {

    @Test
    fun sendRequestPropagatesTypedResultsAndTdErrors() = runBlocking {
        val td = FakeTdTransport()
        td.respond(TdApi.GetMe::class.java, TdApi.User().also { it.id = 42L })
        assertEquals(42L, td.sendRequest(TdApi.GetMe()).id)

        td.fail(TdApi.SendMessage::class.java, TdError(400, "CHAT_WRITE_FORBIDDEN"))
        try {
            td.sendRequest(TdApi.SendMessage())
            fail("expected TdError")
        } catch (e: TdError) {
            assertEquals(400, e.code)
            assertEquals("CHAT_WRITE_FORBIDDEN", e.errorMessage)
        }
    }

    @Test
    fun sendRequestCancelsCleanlyWhenCallerIsCancelled() = runBlocking {
        val td = FakeTdTransport()
        td.onAsync(TdApi.GetMe::class.java) { _, _, _ -> /* never completes */ }

        val job = launch(Dispatchers.Default) {
            td.sendRequest(TdApi.GetMe())
        }
        withTimeout(5_000) { while (td.requestsOfType<TdApi.GetMe>().isEmpty()) delay(2) }
        job.cancel()
        job.join()
        assertTrue(job.isCancelled)
    }

    @Test
    fun fileAndMessageBurstsNeverDropAuthOrSendResultUpdates() = runBlocking {
        val router = TdUpdateRouter()
        val seenAuth = Collections.synchronizedList(ArrayList<TdApi.UpdateAuthorizationState>())
        val seenSend = Collections.synchronizedList(ArrayList<TdApi.UpdateMessageSendSucceeded>())

        val collector = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            router.updates.collect { u ->
                when (u) {
                    is TdApi.UpdateAuthorizationState -> seenAuth += u
                    is TdApi.UpdateMessageSendSucceeded -> seenSend += u
                    else -> Unit
                }
            }
        }
        // Let merge subscribe to all inner flows before dispatching bursts.
        delay(20)

        repeat(4_000) { router.dispatch(TdApi.UpdateFile()) }
        repeat(4_000) { router.dispatch(TdApi.UpdateNewMessage()) }
        router.dispatch(TdApi.UpdateAuthorizationState(TdApi.AuthorizationStateReady()))
        router.dispatch(TdApi.UpdateMessageSendSucceeded().also { it.oldMessageId = 99L })

        withTimeout(5_000) {
            while (seenAuth.isEmpty() || seenSend.isEmpty()) delay(5)
        }
        collector.cancel()

        assertTrue(seenAuth.any { it.authorizationState is TdApi.AuthorizationStateReady })
        assertEquals(99L, seenSend.single().oldMessageId)
    }

    @Test
    fun authUpdateIsReplayedToLateCollectorAndClearedOnReset() = runBlocking {
        val router = TdUpdateRouter()
        router.dispatch(TdApi.UpdateAuthorizationState(TdApi.AuthorizationStateWaitTdlibParameters()))

        val seen = Collections.synchronizedList(ArrayList<TdApi.Object>())
        val firstCollector = launch(Dispatchers.Default) {
            router.updates.collect { seen += it }
        }
        withTimeout(5_000) { while (seen.isEmpty()) delay(5) }
        firstCollector.cancel()
        assertTrue(seen.first() is TdApi.UpdateAuthorizationState)

        router.resetAuthReplay()
        val seenAfterReset = Collections.synchronizedList(ArrayList<TdApi.Object>())
        val secondCollector = launch(Dispatchers.Default) {
            router.updates.collect { seenAfterReset += it }
        }
        delay(50)
        secondCollector.cancel()
        assertTrue("replayed auth update must be cleared on reset", seenAfterReset.isEmpty())
    }
}
