package com.example.telegramstorage.api

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import org.drinkless.tdlib.TdApi

/**
 * In-memory [TdTransport] for tests. It answers requests with scripted responses, records every
 * request, and lets the test push updates (UpdateFile, UpdateMessageSendSucceeded, ...) by hand.
 *
 * Handlers are keyed by request class: `td.respond(TdApi.GetMe::class.java, user)`. A request with
 * no handler is answered with [TdApi.Ok], which is right for the requests that return Ok
 * (LogOut, DeleteFile, DeleteMessages, ...).
 *
 * By default requests are answered synchronously inside [send]; use [onAsync] when a test needs
 * to hold a request in flight across threads (e.g. concurrency, cancellation, or timeout tests).
 */
class FakeTdTransport : TdTransport {
    private val updateFlow = MutableSharedFlow<TdApi.Object>(extraBufferCapacity = 256)
    private val handlers = HashMap<Class<*>, (TdApi.Function<*>, (TdApi.Object) -> Unit, (TdError) -> Unit) -> Unit>()
    private val recorded = ArrayList<TdApi.Function<*>>()

    @Volatile
    var closed = false
        private set

    override val updates: Flow<TdApi.Object> get() = updateFlow

    /** How many collectors are subscribed to [updates]; tests wait for this before emitting. */
    val updateSubscribers: Int get() = updateFlow.subscriptionCount.value

    /** Every request sent so far, oldest first. */
    val requests: List<TdApi.Function<*>> get() = synchronized(recorded) { recorded.toList() }

    inline fun <reified F : TdApi.Function<*>> requestsOfType(): List<F> = requests.filterIsInstance<F>()

    /** Answer requests of class [type] synchronously with what [handler] returns. Throw a [TdError] to fail. */
    fun <R : TdApi.Object, F : TdApi.Function<R>> on(type: Class<F>, handler: (F) -> R) {
        synchronized(handlers) {
            @Suppress("UNCHECKED_CAST")
            handlers[type] = { request, onResult, onError ->
                try {
                    onResult(handler(request as F))
                } catch (e: TdError) {
                    onError(e)
                }
            }
        }
    }

    /**
     * Answer requests of class [type] asynchronously by invoking [onResult] or [onError] whenever
     * the test chooses (on any thread).
     */
    fun <R : TdApi.Object, F : TdApi.Function<R>> onAsync(
        type: Class<F>,
        handler: (request: F, onResult: (R) -> Unit, onError: (TdError) -> Unit) -> Unit,
    ) {
        synchronized(handlers) {
            @Suppress("UNCHECKED_CAST")
            handlers[type] = { request, onResult, onError ->
                handler(request as F, { r -> onResult(r) }, onError)
            }
        }
    }

    fun <R : TdApi.Object, F : TdApi.Function<R>> respond(type: Class<F>, response: R) = on(type) { response }

    fun fail(type: Class<out TdApi.Function<*>>, error: TdError) {
        synchronized(handlers) {
            handlers[type] = { _, _, onError -> onError(error) }
        }
    }

    fun clearHandler(type: Class<out TdApi.Function<*>>) {
        synchronized(handlers) { handlers.remove(type) }
    }

    /** Push an update to everyone collecting [updates]. */
    fun emitUpdate(update: TdApi.Object) {
        check(updateFlow.tryEmit(update)) { "update buffer full" }
    }

    override fun <R : TdApi.Object> send(
        function: TdApi.Function<R>,
        onResult: (R) -> Unit,
        onError: (TdError) -> Unit,
    ) {
        synchronized(recorded) { recorded += function }
        val handler = synchronized(handlers) { handlers[function.javaClass] }
        @Suppress("UNCHECKED_CAST")
        if (handler == null) {
            onResult(TdApi.Ok() as R)
            return
        }
        handler(
            function,
            { obj ->
                @Suppress("UNCHECKED_CAST")
                onResult(obj as R)
            },
            onError,
        )
    }

    override fun close() {
        closed = true
    }
}
