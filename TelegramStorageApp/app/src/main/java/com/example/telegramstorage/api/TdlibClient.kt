package com.example.telegramstorage.api

import android.util.Log
import com.example.telegramstorage.BuildConfig
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Isolates critical TDLib updates from high-volume progress/chat traffic:
 *
 * - [TdApi.UpdateAuthorizationState]: replayed (`replay = 1`) so an early update pushed on client
 *   creation is never missed, and never evicted by [TdApi.UpdateFile] or [TdApi.UpdateNewMessage].
 * - [TdApi.UpdateMessageSendSucceeded] / [TdApi.UpdateMessageSendFailed]: delivered via a per-collector
 *   unbounded [Channel] (`Channel.UNLIMITED`), so upload confirmations are never dropped even if
 *   another collector is slow or file updates burst.
 * - [TdApi.UpdateFile] & [TdApi.UpdateNewMessage]: separate `DROP_OLDEST` buffers so bursts only
 *   drop stale ticks within their own category and never block TDLib's callback thread.
 */
internal class TdUpdateRouter(
    private val onDrop: (String) -> Unit = { msg -> Log.w(TAG, msg) },
) {
    private val authUpdates = MutableSharedFlow<TdApi.UpdateAuthorizationState>(
        replay = 1,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val sendResultSubscribers = CopyOnWriteArrayList<Channel<TdApi.Object>>()
    private val sendResultUpdates: Flow<TdApi.Object> = flow {
        val channel = Channel<TdApi.Object>(Channel.UNLIMITED)
        sendResultSubscribers.add(channel)
        try {
            for (item in channel) {
                emit(item)
            }
        } finally {
            sendResultSubscribers.remove(channel)
            channel.close()
        }
    }
    private val fileUpdates = MutableSharedFlow<TdApi.UpdateFile>(
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val newMessageUpdates = MutableSharedFlow<TdApi.UpdateNewMessage>(
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    val updates: Flow<TdApi.Object> = merge(
        authUpdates,
        sendResultUpdates,
        fileUpdates,
        newMessageUpdates,
    )

    fun dispatch(obj: TdApi.Object) {
        when (obj) {
            is TdApi.UpdateAuthorizationState -> {
                if (!authUpdates.tryEmit(obj)) {
                    onDrop("Dropped UpdateAuthorizationState (${obj.authorizationState?.javaClass?.simpleName})")
                }
            }
            is TdApi.UpdateMessageSendSucceeded,
            is TdApi.UpdateMessageSendFailed,
            -> {
                for (subscriber in sendResultSubscribers) {
                    val result = subscriber.trySend(obj)
                    if (result.isFailure && !result.isClosed) {
                        onDrop("Failed to enqueue ${obj.javaClass.simpleName} for subscriber")
                    }
                }
            }
            is TdApi.UpdateFile -> {
                if (!fileUpdates.tryEmit(obj)) {
                    onDrop("Dropped UpdateFile")
                }
            }
            is TdApi.UpdateNewMessage -> {
                if (!newMessageUpdates.tryEmit(obj)) {
                    onDrop("Dropped UpdateNewMessage")
                }
            }
            else -> Unit
        }
    }

    /** Clears replayed auth state when tearing down a closed client so a fresh client starts clean. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun resetAuthReplay() {
        authUpdates.resetReplayCache()
    }

    private companion object {
        const val TAG = "TdUpdateRouter"
    }
}

/**
 * Concrete [TdTransport] backed by TDLib's Java binding ([Client] + [TdApi]).
 *
 * Requests and results are the binding's own typed classes; nothing is converted. The client is
 * created lazily, and a missing or broken native library surfaces as a readable [TdError] on
 * screen instead of a crash.
 */
class TdlibClient : TdTransport {

    private val router = TdUpdateRouter { msg -> Log.w(TAG, msg) }
    override val updates: Flow<TdApi.Object> = router.updates

    private var client: Client? = null
    private var loggingConfigured = false

    @Synchronized
    private fun ensureClient(): Client {
        client?.let { return it }
        try {
            configureLoggingOnce()
            val exceptionHandler = Client.ExceptionHandler { e -> Log.e(TAG, "TDLib exception (${e.javaClass.simpleName})") }
            val c = Client.create({ obj -> router.dispatch(obj) }, exceptionHandler, exceptionHandler)
            client = c
            return c
        } catch (t: Throwable) {
            // Includes UnsatisfiedLinkError / NoClassDefFoundError when the native library is missing.
            Log.e(TAG, "Could not start TDLib (${t.javaClass.simpleName})")
            throw TdError(
                -1,
                "Could not start TDLib: ${t.javaClass.simpleName}: ${t.message}. " +
                    "Check the TDLib dependency in app/build.gradle.",
            )
        }
    }

    private fun configureLoggingOnce() {
        if (loggingConfigured) return
        try {
            val verbosity = if (BuildConfig.DEBUG) 2 else 0
            Client.execute(TdApi.SetLogVerbosityLevel(verbosity))
            if (!BuildConfig.DEBUG) {
                Client.execute(TdApi.SetLogStream(TdApi.LogStreamEmpty()))
            }
            loggingConfigured = true
        } catch (t: Throwable) {
            Log.w(TAG, "Could not configure TDLib log verbosity (${t.javaClass.simpleName})")
        }
    }

    override fun <R : TdApi.Object> send(
        function: TdApi.Function<R>,
        onResult: (R) -> Unit,
        onError: (TdError) -> Unit,
    ) {
        val tdClient = try {
            ensureClient()
        } catch (e: TdError) {
            onError(e)
            return
        }
        try {
            tdClient.send(function) { obj ->
                try {
                    if (obj is TdApi.Error) {
                        onError(TdError(obj.code, obj.message ?: "Unknown error"))
                    } else {
                        // TDLib answers a Function<R> with an R (or an Error, handled above).
                        @Suppress("UNCHECKED_CAST")
                        onResult(obj as R)
                    }
                } catch (t: Throwable) {
                    Log.e(TAG, "Handler for ${function.javaClass.simpleName} failed (${t.javaClass.simpleName})")
                }
            }
        } catch (t: Throwable) {
            onError(TdError(-1, "TDLib send failed: ${t.javaClass.simpleName}: ${t.message}"))
        }
    }

    /**
     * The Java binding has no `Client.close()`: TDLib is shut down by sending [TdApi.Close] and
     * waiting for `AuthorizationStateClosed` (see `AuthService`). After that this client id is
     * dead, so drop it and clear replayed auth state so the next [send] starts fresh.
     */
    override fun close() {
        synchronized(this) { client = null }
        router.resetAuthReplay()
    }

    private companion object {
        const val TAG = "TdlibClient"
    }
}
