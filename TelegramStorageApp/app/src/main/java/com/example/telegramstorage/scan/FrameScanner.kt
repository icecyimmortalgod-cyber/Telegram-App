package com.example.telegramstorage.scan

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Scores one video frame: 0 means "ordinary", 1 means "private". The real implementation wraps an
 * on-device image model. Which model is not decided yet; it is to be tested on the phone first.
 * Nothing leaves the phone.
 */
interface FrameScorer {
    suspend fun score(frame: Bitmap): Float
}

/**
 * Frame scan for videos from private folders. It only ever decides "private" or "cannot tell": a video
 * that is not clearly private keeps waiting for the user, and a failure of any kind (no model, a video
 * that cannot be read, a model error) leaves it waiting too. The scan never sends anything to a normal
 * channel. Until a [FrameScorer] is installed, [scan] is not used and every video waits, as before.
 */
object FrameScan {
    const val FRAME_COUNT = 5
    /** A frame counts as private from this score up. To be tuned on real videos. */
    const val THRESHOLD = 0.8f
    /** Frames that must reach [THRESHOLD] for the video to go to Private. */
    const val MIN_HITS = 2

    @Volatile
    var scorer: FrameScorer? = null

    /** True when enough of the scored frames are private. With fewer frames than [minHits], all of them must be. */
    internal fun isPrivate(scores: List<Float>, threshold: Float = THRESHOLD, minHits: Int = MIN_HITS): Boolean {
        if (scores.isEmpty()) return false
        return scores.count { it >= threshold } >= minOf(minHits, scores.size)
    }

    /** Evenly spaced sample points inside the video (never the very first or last instant), in microseconds. */
    internal fun sampleTimesMicros(durationMs: Long, count: Int = FRAME_COUNT): List<Long> {
        if (durationMs <= 0L || count <= 0) return emptyList()
        return (1..count).map { i -> durationMs * 1000L * i / (count + 1) }
    }

    /**
     * True = private, false = not clearly private, null = could not tell. Both false and null mean
     * "keep waiting". Never logs the uri or anything about the video.
     */
    suspend fun scan(ctx: Context, uri: Uri): Boolean? {
        val model = scorer ?: return null
        val frames = withContext(Dispatchers.IO) { extractFrames(ctx, uri) }
        if (frames.isEmpty()) return null
        return try {
            val scores = frames.mapNotNull { frame -> runCatching { model.score(frame) }.getOrNull() }
            // If most frames could not be scored the result is not trustworthy.
            if (scores.size * 2 < frames.size) null else isPrivate(scores)
        } catch (e: CancellationException) {
            throw e
        } finally {
            frames.forEach { it.recycle() }
        }
    }

    private fun extractFrames(ctx: Context, uri: Uri): List<Bitmap> {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(ctx, uri)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return emptyList()
            sampleTimesMicros(durationMs).mapNotNull { t ->
                retriever.getFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
        } catch (e: Exception) {
            emptyList()
        } finally {
            try { retriever.release() } catch (ignored: Exception) {}
        }
    }
}
