package com.example.telegramstorage.upload

import android.os.SystemClock
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.PendingUpload
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the uploads that are running right now are doing. [UploadWorker] writes it for every file
 * (manual, shared from the gallery, or auto backup); several files can be in flight at once.
 *
 * Two views of the same data:
 * - [items]: one entry per file of this run, for the upload queue sheet (percent, speed and time left per file).
 * - [state]: a single combined [Snapshot] for the progress ring, the home row and the notification.
 */
object UploadTracker {
    enum class Step { QUEUED, PREPARING, SENDING, SAVED }

    /** One file of the current run. Waiting files are not here: the sheet reads them from the queue. */
    data class Item(
        val id: Long,
        val name: String,
        val category: FileCategory,
        val fromBackup: Boolean,
        val sizeBytes: Long,
        val step: Step,
        /** 0..100 while sending, -1 when not known (yet). */
        val percent: Int,
        /** Bytes sent so far (estimated from [percent]); 0 when the size is unknown. */
        val sentBytes: Long,
        /** Bytes per second over the last few seconds, 0 until known. */
        val speedBps: Long,
        /** Seconds left, -1 when not known. */
        val etaSeconds: Long,
        val samples: List<Sample> = emptyList(),
    )

    data class Sample(val atMs: Long, val bytes: Long)

    /** Everything that is uploading at once, folded into one picture. */
    data class Snapshot(
        val name: String,
        val fromBackup: Boolean,
        val sizeBytes: Long,
        val step: Step,
        /** 0..100 over all running files while sending, -1 when not known (yet). */
        val percent: Int,
        /** Bytes per second, all running files together; 0 until known. */
        val speedBps: Long,
        /** Seconds left, -1 when not known. */
        val etaSeconds: Long,
        /** How many files are being prepared or sent right now. */
        val activeCount: Int = 1,
    )

    /** Replaceable for tests. */
    internal var clock: () -> Long = { SystemClock.elapsedRealtime() }

    private val _items = MutableStateFlow<List<Item>>(emptyList())
    val items: StateFlow<List<Item>> = _items.asStateFlow()

    private val _state = MutableStateFlow<Snapshot?>(null)
    val state: StateFlow<Snapshot?> = _state.asStateFlow()

    private var runOpen = false

    /**
     * A new run of the worker starts. Files saved in earlier runs stay listed as "Done" (the newest
     * [KEEP_DONE] of them) until the user taps Clear, so it is always clear what has been uploaded.
     */
    @Synchronized
    fun beginRun() {
        runOpen = true
        val saved = _items.value.filter { it.step == Step.SAVED }
        val others = _items.value.filter { it.step != Step.SAVED }
        publish(others + saved.takeLast(KEEP_DONE))
    }

    @Synchronized
    fun preparing(item: PendingUpload) {
        val fresh = Item(
            id = item.id,
            name = item.displayName,
            category = item.category,
            fromBackup = item.source == PendingUpload.SOURCE_BACKUP,
            sizeBytes = item.size,
            step = Step.PREPARING,
            percent = -1,
            sentBytes = 0L,
            speedBps = 0L,
            etaSeconds = -1L,
        )
        runOpen = true
        publish(_items.value.filterNot { it.id == item.id } + fresh)
    }

    @Synchronized
    fun sending(id: Long) {
        val now = clock()
        change(id) { it.copy(step = Step.SENDING, percent = 0, samples = listOf(Sample(now, 0L))) }
    }

    @Synchronized
    fun progress(id: Long, percent: Int) {
        val now = clock()
        change(id) { s ->
            val sent = if (s.sizeBytes > 0) s.sizeBytes * percent / 100 else 0L
            // Speed over a sliding window of the last few seconds: steadier than "since the start".
            val samples = (s.samples + Sample(now, sent)).filter { now - it.atMs <= WINDOW_MS }
            val first = samples.first()
            val spanMs = now - first.atMs
            val speed = if (spanMs >= MIN_SPAN_MS && sent > first.bytes) (sent - first.bytes) * 1000 / spanMs else s.speedBps
            val eta = if (speed > 0 && s.sizeBytes > sent) (s.sizeBytes - sent) / speed else -1L
            s.copy(step = Step.SENDING, percent = percent, sentBytes = sent, speedBps = speed, etaSeconds = eta, samples = samples)
        }
    }

    @Synchronized
    fun saved(id: Long) {
        change(id) {
            it.copy(
                step = Step.SAVED, percent = 100, sentBytes = it.sizeBytes, speedBps = 0L, etaSeconds = 0L,
                samples = emptyList(),
            )
        }
    }

    /** A file left the run without being saved (failed, cancelled or put back in the queue). */
    @Synchronized
    fun drop(id: Long) {
        publish(_items.value.filterNot { it.id == id })
    }

    /** The run is over: nothing is uploading any more. The saved files stay listed until [clearDone]. */
    @Synchronized
    fun finishRun() {
        runOpen = false
        publish(_items.value.filter { it.step == Step.SAVED })
    }

    /** Remove the "done" entries from the sheet. */
    @Synchronized
    fun clearDone() {
        publish(_items.value.filter { it.step != Step.SAVED })
    }

    private fun change(id: Long, transform: (Item) -> Item) {
        publish(_items.value.map { if (it.id == id) transform(it) else it })
    }

    private fun publish(list: List<Item>) {
        _items.value = list
        _state.value = fold(list, runOpen)
    }

    internal fun fold(list: List<Item>, runOpen: Boolean): Snapshot? {
        val running = list.filter { it.step != Step.SAVED }
        if (running.isEmpty()) {
            // Everything of this run is saved but the run has not ended yet: say "Saved" until it does.
            val last = list.lastOrNull() ?: return null
            if (!runOpen) return null
            return Snapshot(last.name, last.fromBackup, last.sizeBytes, Step.SAVED, 100, 0L, 0L, 0)
        }
        val sending = running.filter { it.step == Step.SENDING }
        val lead = sending.firstOrNull() ?: running.first()
        val known = sending.filter { it.sizeBytes > 0 }
        val totalSize = known.sumOf { it.sizeBytes }
        val totalSent = known.sumOf { it.sentBytes }
        val percent = when {
            sending.isEmpty() -> -1
            totalSize > 0 -> (totalSent * 100 / totalSize).toInt().coerceIn(0, 100)
            else -> lead.percent
        }
        val speed = sending.sumOf { it.speedBps }
        val eta = if (speed > 0 && totalSize > totalSent) (totalSize - totalSent) / speed else -1L
        return Snapshot(
            name = lead.name,
            fromBackup = lead.fromBackup,
            sizeBytes = running.sumOf { it.sizeBytes.coerceAtLeast(0L) },
            step = if (sending.isNotEmpty()) Step.SENDING else Step.PREPARING,
            percent = percent,
            speedBps = speed,
            etaSeconds = eta,
            activeCount = running.size,
        )
    }

    /** How many finished files the queue sheet remembers between runs. */
    internal const val KEEP_DONE = 100

    private const val WINDOW_MS = 5_000L
    private const val MIN_SPAN_MS = 800L
}
