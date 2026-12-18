package com.example.telegramstorage.scan

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.nio.FloatBuffer
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Singleton
class NudeNetLabeler @Inject constructor(
    @ApplicationContext private val context: Context,
) : PrivateLabeler {

    private val lock = Any()
    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null

    override suspend fun label(file: File, mime: String): LabelResult? = withContext(Dispatchers.Default) {
        val s = session() ?: return@withContext null
        val frames: List<Bitmap>
        var durationMs = 0L
        if (mime.startsWith("video/")) {
            val r = extractFrames(file)
            frames = r.first
            durationMs = r.second
        } else if (mime.startsWith("image/")) {
            frames = listOfNotNull(decodeImage(file))
        } else {
            return@withContext null
        }
        if (frames.isEmpty()) return@withContext null
        try {
            val perFrame = ArrayList<Set<String>>()
            var scored = 0
            val frameBest = ArrayList<FloatArray>()
            for (frame in frames) {
                val best = runCatching { infer(s, frame) }.getOrNull() ?: continue
                scored++
                frameBest += best
                perFrame += NudeNetMapping.codesFor(best)
            }
            if (scored * 2 < frames.size) return@withContext null
            val codes = NudeNetMapping.combine(perFrame)
            val labels = LabelTaxonomy.labels.filter { it.code in codes }
            val score = frameBest.maxOfOrNull { NudeNetMapping.topScoreFor(it, codes) } ?: 0f
            LabelResult(labels, score, durationMs, NudeNetMapping.VERSION)
        } finally {
            frames.forEach { it.recycle() }
        }
    }

    private fun session(): OrtSession? = synchronized(lock) {
        session?.let { return it }
        val bytes = runCatching { context.assets.open(MODEL_ASSET).use { it.readBytes() } }.getOrNull() ?: return null
        val e = OrtEnvironment.getEnvironment()
        val s = runCatching { e.createSession(bytes, OrtSession.SessionOptions()) }.getOrNull() ?: return null
        env = e
        session = s
        s
    }

    private fun infer(s: OrtSession, frame: Bitmap): FloatArray {
        val size = NudeNetMapping.INPUT
        val side = maxOf(frame.width, frame.height)
        val square = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(square)
        canvas.drawColor(android.graphics.Color.BLACK)
        canvas.drawBitmap(frame, 0f, 0f, null)
        val scaled = Bitmap.createScaledBitmap(square, size, size, true)
        square.recycle()
        val pixels = IntArray(size * size)
        scaled.getPixels(pixels, 0, size, 0, 0, size, size)
        scaled.recycle()
        val plane = size * size
        val data = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val p = pixels[i]
            data[i] = ((p shr 16) and 0xFF) / 255f
            data[plane + i] = ((p shr 8) and 0xFF) / 255f
            data[2 * plane + i] = (p and 0xFF) / 255f
        }
        val e = env ?: throw IllegalStateException()
        OnnxTensor.createTensor(e, FloatBuffer.wrap(data), longArrayOf(1, 3, size.toLong(), size.toLong())).use { input ->
            s.run(mapOf(s.inputNames.first() to input)).use { out ->
                @Suppress("UNCHECKED_CAST")
                val value = out[0].value as Array<Array<FloatArray>>
                val channels = value[0]
                val flat = FloatArray(channels.size * channels[0].size)
                var k = 0
                for (row in channels) for (v in row) flat[k++] = v
                return NudeNetMapping.bestScores(flat, channels[0].size, channels.size - 4)
            }
        }
    }

    private fun decodeImage(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (bounds.outWidth / sample > MAX_SIDE * 2 || bounds.outHeight / sample > MAX_SIDE * 2) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun extractFrames(file: File): Pair<List<Bitmap>, Long> {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.path)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val frames = FrameScan.sampleTimesMicros(durationMs).mapNotNull {
                retriever.getFrameAtTime(it, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
            frames to durationMs
        } catch (e: Exception) {
            emptyList<Bitmap>() to 0L
        } finally {
            try { retriever.release() } catch (ignored: Exception) {}
        }
    }

    private companion object {
        const val MODEL_ASSET = "nudenet/320n.onnx"
        const val MAX_SIDE = 640
    }
}
