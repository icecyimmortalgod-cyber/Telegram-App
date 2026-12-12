package com.example.telegramstorage.data

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Finds when a photo or video was TAKEN (not when it was uploaded).
 *
 * Order of trust:
 *  1. Photos: EXIF "date taken".  Videos: the creation date stored inside the file.
 *  2. The gallery's own "date taken" (MediaStore).
 *  3. The file's last-modified time (good for screenshots and downloaded images).
 * Returns null if nothing believable is found; callers then fall back to the upload date.
 */
object CaptureDate {
    private const val MIN_MILLIS = 631_152_000_000L // 1990-01-01

    fun find(ctx: Context, uri: Uri, copy: File, category: FileCategory): Date? {
        if (category != FileCategory.IMAGES && category != FileCategory.VIDEOS) return null
        val inFile = if (category == FileCategory.IMAGES) {
            fromExifUri(ctx, uri) ?: fromExif(copy)
        } else {
            fromVideo(copy)
        }
        return valid(inFile)
            ?: valid(queryMillis(ctx, uri, MediaStore.Images.ImageColumns.DATE_TAKEN))
            ?: valid(queryMillis(ctx, uri, MediaStore.MediaColumns.DATE_MODIFIED)?.let { it * 1000 })
            ?: valid(queryMillis(ctx, uri, DocumentsContract.Document.COLUMN_LAST_MODIFIED))
    }

    private fun valid(millis: Long?): Date? =
        millis?.takeIf { it in MIN_MILLIS..(System.currentTimeMillis() + 24 * 3600_000L) }?.let { Date(it) }

    private fun valid(date: Date?): Date? = valid(date?.time)

    private fun fromExifUri(ctx: Context, uri: Uri): Date? = try {
        ctx.contentResolver.openInputStream(uri)?.use { stream ->
            parseExifDate(ExifInterface(stream))
        }
    } catch (_: Exception) {
        null
    }

    private fun fromExif(file: File): Date? = try {
        parseExifDate(ExifInterface(file.absolutePath))
    } catch (_: Exception) {
        null
    }

    private fun parseExifDate(exif: ExifInterface): Date? {
        val raw = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
            ?: exif.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED)
            ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
        // EXIF has no time zone; it is the phone's local time when the photo was taken.
        return raw?.let { SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(it.trim()) }
    }

    private fun fromVideo(file: File): Date? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(file.absolutePath)
            val raw = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE) ?: return null
            // e.g. 20261102T143105.000Z (UTC)
            SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }
                .parse(raw.take(15))
        } catch (e: Exception) {
            null
        } finally {
            try { r.release() } catch (ignored: Exception) {}
        }
    }

    private fun queryMillis(ctx: Context, uri: Uri, column: String): Long? = try {
        ctx.contentResolver.query(uri, arrayOf(column), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    } catch (e: Exception) {
        null // not every provider has every column
    }
}
