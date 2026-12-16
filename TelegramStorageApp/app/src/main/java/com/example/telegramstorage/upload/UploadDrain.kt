package com.example.telegramstorage.upload

import com.example.telegramstorage.api.TD_ERROR_CHARGING_LOST
import com.example.telegramstorage.api.TD_ERROR_WIFI_LOST
import com.example.telegramstorage.api.TdError
import com.example.telegramstorage.data.PendingUpload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** What [UploadDrain] needs from the persisted queue (implemented by [UploadQueue]). */
interface UploadJobs {
    suspend fun next(): PendingUpload?
    suspend fun markUploading(item: PendingUpload)
    suspend fun requeue(item: PendingUpload)
    suspend fun markFailed(item: PendingUpload, error: String)
    suspend fun complete(item: PendingUpload)

    /** True while at least one queued item remains (default true for simple test doubles). */
    suspend fun hasQueued(): Boolean = true

    /** The user cancelled [item]: forget it without uploading (default: same as [complete]). */
    suspend fun discard(item: PendingUpload) = complete(item)
}

/** Thrown by the upload attempt when the user cancelled that file; the drain drops it and carries on. */
class UploadCancelledException : Exception("Upload cancelled")

/** How a drain run ended. */
internal sealed class DrainResult {
    /** The queue is empty; [failures] files were marked failed during this run. */
    data class Finished(val failures: Int) : DrainResult()

    /** Not the files' fault (no Wi-Fi, flood wait, Wi-Fi/charging lost): the rest stays queued, run again later. */
    object RetryLater : DrainResult()
}

/**
 * The upload loop of [UploadWorker], without any Android dependency so it can be unit tested:
 * takes queued files one at a time, uploads each (retrying transient errors a few times), and
 * records the outcome in the queue.
 *
 * Per file: success removes it; a problem with the file itself marks it failed and carries on with
 * the next file; Wi-Fi/charging loss, flood waits and connection problems ([shouldPause]) put it back in the queue and stop the run ([DrainResult.RetryLater]); cancelling the run
 * puts it back in the queue (it was stopped, not failed) and rethrows.
 */
internal class UploadDrain(
    private val jobs: UploadJobs,
    private val canUpload: () -> Boolean,
    /** One upload attempt for [PendingUpload]; throws on failure. */
    private val upload: suspend (PendingUpload) -> Unit,
    private val onStart: (PendingUpload) -> Unit = {},
    /** Called once when [PendingUpload] reaches a terminal state for this run ([succeeded] = true on save). */
    private val onFinish: (PendingUpload, Boolean) -> Unit = { _, _ -> },
    private val backoffMs: (attempt: Int) -> Long = UploadRetryPolicy::backoffWithJitterMs,
    private val log: (message: String, error: Throwable?) -> Unit = { _, _ -> },
    /** True when a failure is the connection's fault: the file stays queued and the run stops. */
    private val shouldPause: (PendingUpload, Exception) -> Boolean = { _, _ -> false },
) {

    suspend fun run(): DrainResult {
        var failures = 0
        while (true) {
            if (!canUpload()) {
                if (!jobs.hasQueued()) break
                return DrainResult.RetryLater // wait for Wi-Fi / charging
            }
            val item = jobs.next() ?: break
            jobs.markUploading(item)
            onStart(item)
            var succeeded = false
            try {
                uploadWithRetry(item)
                withContext(NonCancellable) {
                    runCatching { jobs.complete(item) }
                        .onFailure { err -> log("Upload #${item.id} complete cleanup failed", err) }
                }
                succeeded = true
            } catch (e: CancellationException) {
                withContext(NonCancellable) { runCatching { jobs.requeue(item) } } // stopped, not failed: resume later
                throw e
            } catch (e: UploadCancelledException) {
                withContext(NonCancellable) { runCatching { jobs.discard(item) } } // cancelled by the user
            } catch (e: TdError) {
                if (e.code == TD_ERROR_WIFI_LOST || e.code == TD_ERROR_CHARGING_LOST || e.isFloodWait || e.retryAfterSeconds != null) {
                    // Not the file's fault: keep it queued and try again later (WorkManager backoff).
                    withContext(NonCancellable) { runCatching { jobs.requeue(item) } }
                    return DrainResult.RetryLater
                }
                log("Upload #${item.id} failed", e)
                if (shouldPause(item, e)) {
                    withContext(NonCancellable) { runCatching { jobs.requeue(item) } }
                    return DrainResult.RetryLater
                }
                withContext(NonCancellable) { runCatching { jobs.markFailed(item, e.errorMessage) } }
                failures++
            } catch (e: Exception) {
                log("Upload #${item.id} failed", e)
                if (shouldPause(item, e)) {
                    withContext(NonCancellable) { runCatching { jobs.requeue(item) } }
                    return DrainResult.RetryLater
                }
                withContext(NonCancellable) { runCatching { jobs.markFailed(item, e.message ?: e.javaClass.simpleName) } }
                failures++
            } finally {
                onFinish(item, succeeded)
            }
        }
        return DrainResult.Finished(failures)
    }

    /** Tries the upload up to [UploadRetryPolicy.MAX_ATTEMPTS] times while the failure looks transient. */
    private suspend fun uploadWithRetry(item: PendingUpload) {
        var attempt = 1
        while (true) {
            try {
                upload(item)
                return
            } catch (e: TdError) {
                if (!UploadRetryPolicy.isTransient(e) || attempt >= UploadRetryPolicy.MAX_ATTEMPTS) throw e
                log("Upload #${item.id} failed (try $attempt), retrying", null)
                delay(backoffMs(attempt))
                onStart(item)
                attempt++
            }
        }
    }
}
