package com.example.telegramstorage.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import android.util.LruCache
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** A small JPEG preview made on the phone before upload (about 10-25 KB). */
class LocalThumb(val file: File, val width: Int, val height: Int)

/** Builds the small preview sent along with an image/video. The original file is untouched. */
object ThumbMaker {
    private const val MAX_SIDE = 320
    private const val QUALITY = 85

    fun make(ctx: Context, uri: Uri, category: FileCategory, outDir: File): LocalThumb? = try {
        val bmp = when (category) {
            FileCategory.IMAGES -> decodeImage(ctx, uri)
            FileCategory.VIDEOS -> videoFrame(ctx, uri)
            else -> null
        }
        bmp?.let { save(it, outDir) }
    } catch (_: Throwable) {
        null // a missing preview must never block an upload
    }

    /** Small bitmap for showing the picked file before upload (null if it cannot be decoded). */
    fun previewBitmap(ctx: Context, uri: Uri, category: FileCategory): Bitmap? = try {
        when (category) {
            FileCategory.IMAGES -> decodeImage(ctx, uri)
            FileCategory.VIDEOS -> videoFrame(ctx, uri)
            else -> null
        }
    } catch (_: Throwable) {
        null
    }

    private fun decodeImage(ctx: Context, uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX_SIDE && bounds.outHeight / (sample * 2) >= MAX_SIDE) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val raw = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: return null
        val orientation = try {
            ctx.contentResolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        return applyExifOrientation(raw, orientation)
    }

    private fun applyExifOrientation(src: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return src
        }
        val rotated = Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
        if (rotated !== src) src.recycle()
        return rotated
    }

    private fun videoFrame(ctx: Context, uri: Uri): Bitmap? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, uri)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                r.getScaledFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, MAX_SIDE, MAX_SIDE)
                    ?: r.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, MAX_SIDE, MAX_SIDE)
            } else {
                r.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: r.getFrameAtTime(0)
            }
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
    }

    private fun save(src: Bitmap, dir: File): LocalThumb {
        val scale = MAX_SIDE.toFloat() / maxOf(src.width, src.height)
        val bmp = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                src,
                (src.width * scale).toInt().coerceAtLeast(1),
                (src.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        } else src
        val out = File.createTempFile("preview_", ".jpg", dir)
        ByteArrayOutputStream().use { bos ->
            bmp.compress(Bitmap.CompressFormat.JPEG, QUALITY, bos)
            out.writeBytes(bos.toByteArray())
        }
        return LocalThumb(out, bmp.width, bmp.height)
    }
}

/**
 * Loads grid previews: instant blurry placeholder from the tiny inline thumbnail,
 * then the real small thumbnail (downloaded once, kept in memory + TDLib's cache).
 */
@Singleton
class ThumbnailLoader @Inject constructor(
    private val repository: TelegramRepository,
) {
    private val memory = object : LruCache<Long, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 12).toInt().coerceAtLeast(4 * 1024 * 1024),
    ) {
        override fun sizeOf(key: Long, value: Bitmap) = value.byteCount
    }
    private val miniCache = LruCache<String, Bitmap>(256)
    private val failedAt = ConcurrentHashMap<Long, Long>()
    private val inFlight = ConcurrentHashMap<Long, CompletableDeferred<Bitmap?>>()
    private val gate = Semaphore(4)

    fun cached(file: TelegramFile): Bitmap? = memory.get(file.id)

    /** Forget the in-memory previews (after the cache on disk was cleared). */
    fun clearMemory() {
        memory.evictAll()
        miniCache.evictAll()
        failedAt.clear()
    }

    /** Tiny (~40 px) preview stored in the database; no network needed. */
    fun mini(file: TelegramFile): Bitmap? {
        val data = file.miniThumb ?: return null
        miniCache.get(data)?.let { return it }
        return try {
            val bytes = Base64.decode(data, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.also { miniCache.put(data, it) }
        } catch (_: Exception) {
            null
        }
    }

    /** Full small thumbnail, or null if the file has none. Deduplicates concurrent loads per file. */
    suspend fun load(file: TelegramFile, maxSidePx: Int): Bitmap? {
        memory.get(file.id)?.let { return it }
        val now = SystemClock.elapsedRealtime()
        val lastFail = failedAt[file.id]
        if (lastFail != null && now - lastFail < NEGATIVE_CACHE_MS) return null

        val mine = CompletableDeferred<Bitmap?>()
        val existing = inFlight.putIfAbsent(file.id, mine)
        if (existing != null) return existing.await()

        return try {
            val path = gate.withPermit { repository.thumbnailPath(file) }
            val bmp = if (path != null) {
                withContext(Dispatchers.IO) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(path, bounds)
                    var sample = 1
                    while (bounds.outWidth / (sample * 2) >= maxSidePx) sample *= 2
                    val decoded = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
                    decoded?.let { upright(it, path) }
                }
            } else null
            if (bmp != null) {
                failedAt.remove(file.id)
                memory.put(file.id, bmp)
            } else {
                failedAt[file.id] = SystemClock.elapsedRealtime()
            }
            mine.complete(bmp)
            bmp
        } catch (t: Throwable) {
            mine.complete(null)
            throw t
        } finally {
            inFlight.remove(file.id, mine)
        }
    }

    /** Originals used as previews can carry an EXIF rotation. */
    private fun upright(src: Bitmap, path: String): Bitmap {
        val degrees = try {
            ExifInterface(path).rotationDegrees
        } catch (_: Exception) {
            0
        }
        if (degrees == 0) return src
        val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
    }

    private companion object {
        const val NEGATIVE_CACHE_MS = 60_000L
    }
}
