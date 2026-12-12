package com.example.telegramstorage.upload

import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.FileStatus
import com.example.telegramstorage.data.PendingUpload

/**
 * Turns the persisted queue (waiting / running / failed files) and what [UploadTracker] knows about
 * the files that are on the wire into the lists and totals the upload queue sheet shows.
 * No Android dependencies, so it is unit tested.
 */
object UploadQueueModel {
    enum class State {
        /** On the wire: has a percent, a speed and a time left. */
        UPLOADING,

        /** Being copied and checked before it is sent. */
        PREPARING,

        /** Picked by an upload lane a moment ago, not reported yet. */
        STARTING,

        /** Waiting for its turn. */
        WAITING,
        FAILED,

        /** Saved in this run. */
        DONE,
    }

    data class Row(
        val id: Long,
        val state: State,
        val name: String,
        val category: FileCategory,
        /** -1 when not known. */
        val sizeBytes: Long,
        val sentBytes: Long,
        /** 0..100, -1 when not known. */
        val percent: Int,
        val speedBps: Long,
        /** Seconds, -1 when not known. */
        val etaSeconds: Long,
        /** 1-based place in the queue for [State.WAITING], otherwise 0. */
        val position: Int,
        val error: String?,
    )

    /** Totals over every file of this batch: running, waiting and already saved. */
    data class Summary(
        /** 0..100, -1 when there is nothing to show. */
        val percent: Int,
        val doneFiles: Int,
        val totalFiles: Int,
        val totalBytes: Long,
        val sentBytes: Long,
        /** All running files together, bytes per second; 0 until known. */
        val speedBps: Long,
        /** Seconds for the whole batch at the current speed, -1 when not known. */
        val etaSeconds: Long,
    )

    data class Model(
        val uploading: List<Row>,
        val waiting: List<Row>,
        val failed: List<Row>,
        val done: List<Row>,
        val summary: Summary,
    ) {
        val isEmpty: Boolean get() = uploading.isEmpty() && waiting.isEmpty() && failed.isEmpty() && done.isEmpty()
    }

    fun build(
        active: List<PendingUpload>,
        failed: List<PendingUpload>,
        tracked: List<UploadTracker.Item>,
    ): Model {
        val byId = tracked.associateBy { it.id }
        val uploading = ArrayList<Row>()
        val waiting = ArrayList<Row>()
        for (p in active) {
            val t = byId[p.id]?.takeIf { it.step != UploadTracker.Step.SAVED }
            when {
                t != null -> uploading += Row(
                    id = p.id,
                    state = if (t.step == UploadTracker.Step.SENDING) State.UPLOADING else State.PREPARING,
                    name = t.name,
                    category = t.category,
                    sizeBytes = if (t.sizeBytes > 0) t.sizeBytes else p.size,
                    sentBytes = t.sentBytes,
                    percent = t.percent,
                    speedBps = t.speedBps,
                    etaSeconds = t.etaSeconds,
                    position = 0,
                    error = null,
                )
                p.status == FileStatus.UPLOADING -> uploading += row(p, State.STARTING, 0)
                else -> waiting += row(p, State.WAITING, waiting.size + 1)
            }
        }
        val done = tracked.filter { it.step == UploadTracker.Step.SAVED }.map { t ->
            Row(t.id, State.DONE, t.name, t.category, t.sizeBytes, t.sizeBytes.coerceAtLeast(0L), 100, 0L, 0L, 0, null)
        }
        val failedRows = failed.map { row(it, State.FAILED, 0) }
        return Model(uploading, waiting, failedRows, done, summarize(uploading, waiting, done))
    }

    private fun row(p: PendingUpload, state: State, position: Int) = Row(
        id = p.id, state = state, name = p.displayName, category = p.category, sizeBytes = p.size,
        sentBytes = 0L, percent = -1, speedBps = 0L, etaSeconds = -1L, position = position, error = p.error,
    )

    private fun summarize(uploading: List<Row>, waiting: List<Row>, done: List<Row>): Summary {
        val files = uploading.size + waiting.size + done.size
        if (files == 0) return Summary(-1, 0, 0, 0L, 0L, 0L, -1L)
        val total = (uploading + waiting + done).sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val sent = uploading.sumOf { it.sentBytes } + done.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val speed = uploading.sumOf { it.speedBps }
        val percent = when {
            total > 0 -> (sent * 100 / total).toInt().coerceIn(0, 100)
            else -> done.size * 100 / files
        }
        val eta = if (speed > 0 && total > sent) (total - sent) / speed else -1L
        return Summary(percent, done.size, files, total, sent, speed, eta)
    }
}
