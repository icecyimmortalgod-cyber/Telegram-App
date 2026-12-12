package com.example.telegramstorage.ocr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** What reading a photo's words gave back. */
sealed interface PhotoTextResult {
    /** [text] may be empty: the photo was read fine and has no words in it. */
    data class Found(val text: String) : PhotoTextResult

    /** The file is not a picture this phone can open; do not try it again. */
    object Unreadable : PhotoTextResult
}

/**
 * Finds the words inside a photo with Google's on-device text recognition (ML Kit, Latin script).
 * The model is part of the app, so the photo never leaves the phone.
 */
class PhotoText {

    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    /** Reads [path]; throws on a recognizer failure (so the caller can retry later). */
    suspend fun read(path: String): PhotoTextResult {
        val bitmap = decode(path) ?: return PhotoTextResult.Unreadable
        try {
            val raw = suspendCancellableCoroutine<String> { cont ->
                recognizer.process(InputImage.fromBitmap(bitmap, 0))
                    .addOnSuccessListener { cont.resume(it.text) }
                    .addOnFailureListener { cont.resumeWithException(it) }
            }
            return PhotoTextResult.Found(PhotoTextLogic.clean(raw))
        } finally {
            bitmap.recycle()
        }
    }

    private fun decode(path: String): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = PhotoTextLogic.sampleSize(bounds.outWidth, bounds.outHeight)
        }
        BitmapFactory.decodeFile(path, options)
    }.getOrNull()
}

/** The pure decisions of [PhotoText] and the worker, kept free of Android types so they can be unit tested. */
internal object PhotoTextLogic {

    /** Photos are read at up to about this many pixels on the longest side: enough for text, light on memory. */
    const val MAX_SIDE = 2048

    /** Longest text kept per photo (a page of a document is a few thousand characters). */
    const val MAX_CHARS = 20_000

    /** Photos bigger than this are skipped (and stay unscanned), to save data. */
    const val MAX_FILE_BYTES = 25L * 1024 * 1024

    /** A power-of-two shrink factor that brings the longest side down to [MAX_SIDE] or a little under 2x of it. */
    fun sampleSize(width: Int, height: Int): Int {
        var sample = 1
        while (maxOf(width, height) / (sample * 2) >= MAX_SIDE) sample *= 2
        return sample
    }

    /** Collapses every run of spaces and line breaks into one space and caps the length. */
    fun clean(raw: String): String {
        val collapsed = raw.trim().replace(Regex("\\s+"), " ")
        return if (collapsed.length <= MAX_CHARS) collapsed else collapsed.substring(0, MAX_CHARS)
    }
}
