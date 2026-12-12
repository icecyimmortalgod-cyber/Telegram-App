package com.example.telegramstorage.ui.detail

import kotlin.math.log10

/** Small text and number rules of the File information screen, free of Android so they can be unit tested. */
object DetailFormat {

    /** "9f3a...c71e": the first and last four characters of a hash (short hashes are shown whole). */
    fun shortHash(hash: String): String =
        if (hash.length <= 10) hash else hash.take(4) + "..." + hash.takeLast(4)

    /** Upper-case extension for the chip ("JPG"), or null when the name has none or it is not a plain extension. */
    fun extension(fileName: String): String? =
        fileName.substringAfterLast('.', "").takeIf { it.isNotEmpty() && it.length <= 5 && it.all { c -> c.isLetterOrDigit() } }
            ?.uppercase()

    /** Where the marker sits on the size ruler: a log scale from 1 KB (left) to 1 GB (right), 0f..1f. */
    fun sizeRuler(bytes: Long): Float {
        if (bytes <= 1024L) return 0f
        return (log10(bytes / 1024.0) / 6.0).toFloat().coerceIn(0f, 1f)
    }

    /** Where the marker sits on the resolution ruler: 0 to 48 megapixels, 0f..1f. */
    fun pixelsRuler(width: Int, height: Int): Float {
        if (width <= 0 || height <= 0) return 0f
        return ((width.toLong() * height) / 48_000_000.0).toFloat().coerceIn(0f, 1f)
    }
}
