package com.example.telegramstorage.api

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.suspendCancellableCoroutine
import org.drinkless.tdlib.TdApi

/**
 * Transport abstraction over TDLib's Java client.
 *
 * Requests are typed [TdApi.Function] objects and each one names its own result type
 * (`TdApi.GetMe` is a `Function<TdApi.User>`), so a call site gets the right class back with no
 * casting. A wrong field name or a type that TDLib removed is a compile error, not a runtime one.
 *
 * Production code uses [TdlibClient]; tests use `FakeTdTransport`.
 */
interface TdTransport {

    /**
     * The updates the app reads: authorization state, message send results, file progress, and
     * incoming messages (used by Saved Messages remote lock). Everything else TDLib pushes
     * (chat, option, user updates...) is dropped before it is emitted.
     */
    val updates: Flow<TdApi.Object>

    /**
     * Sends one request and delivers its response to [onResult], or [onError] on a TDLib error.
     * Several concurrent sends are supported.
     */
    fun <R : TdApi.Object> send(
        function: TdApi.Function<R>,
        onResult: (R) -> Unit,
        onError: (TdError) -> Unit,
    )

    /** Forgets the current client so the next [send] starts a fresh one (see [TdlibClient.close]). */
    fun close()
}

/** Coroutine-friendly wrapper over [TdTransport.send]. */
suspend fun <R : TdApi.Object> TdTransport.sendRequest(function: TdApi.Function<R>): R =
    suspendCancellableCoroutine { continuation ->
        send(
            function,
            onResult = { result -> continuation.resumeWith(Result.success(result)) },
            onError = { error -> continuation.resumeWith(Result.failure(error)) },
        )
    }
