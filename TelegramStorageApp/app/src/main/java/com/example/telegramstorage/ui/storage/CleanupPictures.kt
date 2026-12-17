package com.example.telegramstorage.ui.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import com.example.telegramstorage.data.CleanupMedia

/**
 * Pictures of files that are on this phone, for the Smart cleanup review screen.
 * Everything is read locally; nothing is sent anywhere.
 */
internal object CleanupPictures {

    /** A small picture for a list row (longest side about [px] pixels); null when it cannot be made. */
    fun thumbnail(context: Context, media: CleanupMedia, px: Int): Bitmap? = try {
        if (media.isVideo) videoThumbnail(context, media.uri, px) else decode(context, media.uri, px)
    } catch (_: Throwable) {
        null
    }

    /** A sharp picture for the full-screen look (longest side up to [maxSide] pixels); null for videos or on failure. */
    fun full(context: Context, media: CleanupMedia, maxSide: Int): Bitmap? = try {
        if (media.isVideo) null else decode(context, media.uri, maxSide)
    } catch (_: Throwable) {
        null
    }

    private fun videoThumbnail(context: Context, uri: Uri, px: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= 29) {
            return context.contentResolver.loadThumbnail(uri, Size(px, px), null)
        }
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: retriever.getFrameAtTime(0)
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }
    }

    /** Decodes [uri] no larger than about [targetSide] px on its longest side, upright. */
    private fun decode(context: Context, uri: Uri, targetSide: Int): Bitmap? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= targetSide) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
        val degrees = try {
            resolver.openInputStream(uri)?.use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            } ?: 0
        } catch (_: Exception) {
            0
        }
        if (degrees == 0) return bitmap
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(degrees.toFloat()) }, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }
}
