package com.example.telegramstorage.data

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/** The kinds of clutter "Smart cleanup" looks for. */
enum class CleanupKind { DUPLICATES, SCREENSHOTS, BLURRY, BIG_VIDEOS }

/** One photo or video on this phone, with what the cleanup rules need to judge it. */
data class CleanupMedia(
    val uri: Uri,
    val name: String,
    val size: Long,
    val addedSeconds: Long,
    val isVideo: Boolean,
    val folder: String,
    /** For a duplicate: the name of the identical copy that is kept. Null for every other kind. */
    val duplicateOf: String? = null,
)

/** Everything cleanup found. Items can be in more than one kind (a blurry screenshot, say). */
data class CleanupResult(val byKind: Map<CleanupKind, List<CleanupMedia>>) {
    fun items(kind: CleanupKind): List<CleanupMedia> = byKind[kind].orEmpty()
    fun bytes(kind: CleanupKind): Long = items(kind).sumOf { it.size.coerceAtLeast(0L) }
    val isEmpty: Boolean get() = byKind.values.all { it.isEmpty() }

    companion object {
        val EMPTY = CleanupResult(emptyMap())
    }
}

/**
 * "Smart cleanup": suggests photos and videos on this phone that are probably not worth keeping.
 *
 * - Duplicates: files with exactly the same bytes (same SHA-256). One copy is always kept.
 * - Screenshots: files named or stored as screenshots.
 * - Blurry shots: photos with almost no sharp edges (checked on a small copy of the photo).
 * - Big videos: videos of 200 MB or more.
 *
 * It only suggests. Nothing is removed here; the screen asks first and uses the phone's own bin.
 * Everything runs on this phone; no picture leaves it.
 */
class SmartCleanup(private val context: Context) {

    /** [onProgress] gets a plain step label (see [Step]) plus (done, total) while the scan runs. */
    suspend fun scan(onProgress: (Step, Int, Int) -> Unit = { _, _, _ -> }): CleanupResult =
        withContext(Dispatchers.IO) {
            val media = queryLocalMedia()
            if (media.isEmpty()) return@withContext CleanupResult.EMPTY

            val screenshots = media.filter { SmartCleanupLogic.isScreenshot(it.name, it.folder, it.isVideo) }
            val bigVideos = media.filter { SmartCleanupLogic.isBigVideo(it.size, it.isVideo) }
                .sortedByDescending { it.size }

            val duplicates = findDuplicates(media, onProgress)
            val blurry = findBlurry(media, onProgress)

            CleanupResult(
                mapOf(
                    CleanupKind.DUPLICATES to duplicates,
                    CleanupKind.SCREENSHOTS to screenshots,
                    CleanupKind.BLURRY to blurry,
                    CleanupKind.BIG_VIDEOS to bigVideos,
                ),
            )
        }

    enum class Step { DUPLICATES, BLURRY }

    private suspend fun findDuplicates(media: List<CleanupMedia>, onProgress: (Step, Int, Int) -> Unit): List<CleanupMedia> {
        // Only files of exactly the same size can be identical, so only those are read.
        val sameSize = media.filter { it.size > 0 }.groupBy { it.size }.values.filter { it.size > 1 }.flatten()
        if (sameSize.isEmpty()) return emptyList()
        val byHash = HashMap<String, MutableList<CleanupMedia>>()
        sameSize.forEachIndexed { index, item ->
            currentCoroutineContext().ensureActive()
            onProgress(Step.DUPLICATES, index, sameSize.size)
            sha256(item.uri)?.let { byHash.getOrPut(it) { ArrayList() } += item }
        }
        onProgress(Step.DUPLICATES, sameSize.size, sameSize.size)
        // Remember which copy each extra duplicates, so the review screen can say "same as IMG_0001.jpg".
        return SmartCleanupLogic.duplicatePairs(byHash.values.toList(), { it.addedSeconds }, { it.name })
            .map { (extra, kept) -> extra.copy(duplicateOf = kept.name) }
    }

    private suspend fun findBlurry(media: List<CleanupMedia>, onProgress: (Step, Int, Int) -> Unit): List<CleanupMedia> {
        val photos = media.filter { !it.isVideo && it.size > 0 }
            .sortedByDescending { it.addedSeconds }
            .take(SmartCleanupLogic.MAX_BLUR_CHECKS)
        val out = ArrayList<CleanupMedia>()
        photos.forEachIndexed { index, item ->
            currentCoroutineContext().ensureActive()
            onProgress(Step.BLURRY, index, photos.size)
            val score = sharpness(item.uri)
            if (score != null && SmartCleanupLogic.isBlurry(score)) out += item
        }
        onProgress(Step.BLURRY, photos.size, photos.size)
        return out
    }

    /** Sharpness of a photo on a small copy of it; null when it cannot be read as a picture. */
    private fun sharpness(uri: Uri): Double? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= SmartCleanupLogic.BLUR_SIDE) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val bitmap = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: return null
        try {
            val w = bitmap.width
            val h = bitmap.height
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val gray = IntArray(w * h) { i ->
                val p = pixels[i]
                (((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
            }
            SmartCleanupLogic.laplacianVariance(gray, w, h)
        } finally {
            bitmap.recycle()
        }
    }.getOrNull()

    private fun queryLocalMedia(): List<CleanupMedia> {
        val out = ArrayList<CleanupMedia>()
        val sources = listOf(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI to false,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI to true,
        )
        val projection = buildList {
            add(MediaStore.MediaColumns._ID)
            add(MediaStore.MediaColumns.DISPLAY_NAME)
            add(MediaStore.MediaColumns.SIZE)
            add(MediaStore.MediaColumns.DATE_ADDED)
            if (Build.VERSION.SDK_INT >= 29) add(MediaStore.MediaColumns.RELATIVE_PATH)
        }.toTypedArray()
        // Files still being written (e.g. a video recording) are never offered.
        val selection = if (Build.VERSION.SDK_INT >= 29) "${MediaStore.MediaColumns.IS_PENDING} = 0" else null
        for ((base, isVideo) in sources) {
            runCatching {
                context.contentResolver.query(base, projection, selection, null, null)?.use { c ->
                    val idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    val sizeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                    val addedCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                    val pathCol = if (Build.VERSION.SDK_INT >= 29) c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH) else -1
                    while (c.moveToNext()) {
                        val name = c.getString(nameCol) ?: continue
                        out += CleanupMedia(
                            uri = ContentUris.withAppendedId(base, c.getLong(idCol)),
                            name = name,
                            size = c.getLong(sizeCol),
                            addedSeconds = c.getLong(addedCol),
                            isVideo = isVideo,
                            folder = if (pathCol >= 0) c.getString(pathCol).orEmpty() else "",
                        )
                    }
                }
            }
        }
        return out
    }

    private suspend fun sha256(uri: Uri): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_BYTES)
        context.contentResolver.openInputStream(uri)?.use { input ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        } ?: return null
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    private companion object {
        const val BUFFER_BYTES = 256 * 1024
    }
}

/** The pure decisions of [SmartCleanup], kept free of Android types so they can be unit tested. */
internal object SmartCleanupLogic {

    const val BIG_VIDEO_BYTES = 200L * 1024 * 1024

    /** Photos are checked on a copy about this many pixels on the longest side. */
    const val BLUR_SIDE = 256

    /** Below this sharpness score a photo is called blurry (on the 0-255 grey scale of the small copy). */
    const val BLUR_THRESHOLD = 35.0

    /** Keeps the scan quick on phones with very large galleries: the newest photos are checked. */
    const val MAX_BLUR_CHECKS = 1500

    fun isScreenshot(name: String, folder: String, isVideo: Boolean): Boolean {
        if (isVideo) return false
        return name.contains("screenshot", ignoreCase = true) || folder.contains("screenshots", ignoreCase = true)
    }

    fun isBigVideo(size: Long, isVideo: Boolean): Boolean = isVideo && size >= BIG_VIDEO_BYTES

    fun isBlurry(score: Double): Boolean = score < BLUR_THRESHOLD

    /**
     * From each group of identical files, everything except the one to keep. The oldest copy is kept
     * (the original, not a later "copy"); ties go to the shorter name, then the name itself, so the
     * choice is the same every time.
     */
    fun <T> duplicateExtras(groups: Collection<List<T>>, added: (T) -> Long, name: (T) -> String): List<T> =
        duplicatePairs(groups, added, name).map { it.first }

    /** Same choice as [duplicateExtras], but each extra comes with the copy that is kept (extra, kept). */
    fun <T> duplicatePairs(groups: Collection<List<T>>, added: (T) -> Long, name: (T) -> String): List<Pair<T, T>> =
        groups.filter { it.size > 1 }.flatMap { group ->
            val keep = group.minWithOrNull(compareBy<T>({ added(it) }, { name(it).length }, { name(it) }))
                ?: return@flatMap emptyList<Pair<T, T>>()
            group.filter { it !== keep }.map { it to keep }
        }

    /**
     * Sharpness as the variance of the Laplacian (second derivative) of a grey picture: sharp photos
     * have strong edges and a high value, blurry ones are smooth and score near zero.
     * [gray] holds w*h values 0-255, row by row. Pictures smaller than 3x3 score as sharp (not suggested).
     */
    fun laplacianVariance(gray: IntArray, w: Int, h: Int): Double {
        if (w < 3 || h < 3 || gray.size < w * h) return Double.MAX_VALUE
        var sum = 0.0
        var sumSq = 0.0
        var n = 0
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val i = y * w + x
                val v = (gray[i - w] + gray[i + w] + gray[i - 1] + gray[i + 1] - 4 * gray[i]).toDouble()
                sum += v
                sumSq += v * v
                n++
            }
        }
        val mean = sum / n
        return sumSq / n - mean * mean
    }
}
