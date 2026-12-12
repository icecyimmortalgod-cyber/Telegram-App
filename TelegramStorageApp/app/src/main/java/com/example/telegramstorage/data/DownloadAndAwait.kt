package com.example.telegramstorage.data

import com.example.telegramstorage.R
import com.example.telegramstorage.api.TdError
import com.example.telegramstorage.api.TdTransport
import com.example.telegramstorage.api.sendRequest
import com.example.telegramstorage.ui.UiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.drinkless.tdlib.TdApi
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

internal const val DOWNLOAD_POLL_MS = 10_000L

/**
 * How soon a file that looks inactive is read again before it is called stopped. TDLib may answer
 * `downloadFile` before it marks the download active, so one inactive reading is not proof.
 */
internal const val DOWNLOAD_RECHECK_MS = 1_000L

/** Maximum time a download may stay "active" with zero byte progress before it is cancelled as stalled. */
internal const val DOWNLOAD_STALL_TIMEOUT_MS = 120_000L

/** Readings in a row that must show "not active and not complete" before the download is called stopped. */
private const val STOPPED_READINGS = 2

/**
 * Download TDLib file [fileId] and return it once it is complete (`local.isDownloadingCompleted`).
 *
 * - Starts an asynchronous download and follows `UpdateFile`, so [onProgress] gets 0..100 as bytes
 *   arrive. [fallbackSize] is used while TDLib doesn't know the size yet.
 * - Updates are only a hint: every [pollMs] the file is read back with `GetFile`. That catches a
 *   completion whose update was dropped, a download that TDLib stopped (two inactive readings in a
 *   row), and an active download that makes zero byte progress for [stallTimeoutMs].
 * - On cancellation or any failure, TDLib is told to cancel the download so it does not keep
 *   running in the background.
 */
internal suspend fun TdTransport.downloadAndAwait(
    fileId: Int,
    fallbackSize: Long = 0L,
    onProgress: ((Int) -> Unit)? = null,
    pollMs: Long = DOWNLOAD_POLL_MS,
    stallTimeoutMs: Long = DOWNLOAD_STALL_TIMEOUT_MS,
    clockNanos: () -> Long = System::nanoTime,
): TdApi.File = coroutineScope {
    val transport = this@downloadAndAwait
    val finished = CompletableDeferred<TdApi.File>()
    val lastPercent = AtomicInteger(-1)
    val lastBytes = AtomicLong(-1L)
    val lastProgressNanos = AtomicLong(clockNanos())

    fun onFile(f: TdApi.File) {
        val local = f.local ?: return
        val downloaded = local.downloadedSize
        if (downloaded > lastBytes.get()) {
            lastBytes.set(downloaded)
            lastProgressNanos.set(clockNanos())
        }
        val total = f.size.takeIf { it > 0 } ?: f.expectedSize.takeIf { it > 0 } ?: fallbackSize
        if (total > 0) {
            val percent = (downloaded * 100 / total).toInt().coerceIn(0, 100)
            if (lastPercent.getAndSet(percent) != percent) {
                onProgress?.invoke(percent)
            }
        }
        if (local.isDownloadingCompleted) finished.complete(f)
    }

    // Subscribe BEFORE sending the request so no update can be missed.
    val collector = launch(start = CoroutineStart.UNDISPATCHED) {
        transport.updates.collect { u ->
            if (u is TdApi.UpdateFile) u.file?.takeIf { it.id == fileId }?.let(::onFile)
        }
    }
    var completed = false
    val awaited: TdApi.File = try {
        var current = transport.sendRequest(
            TdApi.DownloadFile().also {
                it.fileId = fileId
                it.priority = 32
                it.offset = 0
                it.limit = 0
                it.synchronous = false
            },
        )
        var inactiveReadings = 0
        val stallLimitNanos = stallTimeoutMs * 1_000_000L
        while (true) {
            onFile(current)
            val local = current.local
            if (local?.isDownloadingCompleted == true) {
                completed = true
                break
            }
            if (local != null && !local.isDownloadingActive) {
                inactiveReadings++
                if (inactiveReadings >= STOPPED_READINGS) {
                    throw TdError(
                        -1,
                        "The download stopped before the file was complete",
                        UiText.of(R.string.error_download_stopped),
                    )
                }
            } else {
                inactiveReadings = 0
                if (stallLimitNanos > 0L && (clockNanos() - lastProgressNanos.get()) >= stallLimitNanos) {
                    throw TdError(
                        -1,
                        "The download stalled before the file was complete",
                        UiText.of(R.string.error_download_stopped),
                    )
                }
            }
            // After an inactive reading look again soon; otherwise wait the normal poll interval.
            val wait = if (inactiveReadings > 0) minOf(pollMs, DOWNLOAD_RECHECK_MS) else pollMs
            val done = withTimeoutOrNull(wait) { finished.await() }
            if (done != null) {
                completed = true
                return@coroutineScope done
            }
            current = transport.sendRequest(TdApi.GetFile(fileId))
        }
        current
    } catch (e: Throwable) {
        if (!completed) {
            withContext(NonCancellable) {
                try {
                    transport.sendRequest(
                        TdApi.CancelDownloadFile().also {
                            it.fileId = fileId
                            it.onlyIfPending = false
                        },
                    )
                } catch (_: Exception) {
                }
            }
        }
        throw e
    } finally {
        collector.cancel()
    }
    awaited
}
