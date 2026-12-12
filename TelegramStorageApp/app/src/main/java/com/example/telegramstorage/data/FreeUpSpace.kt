package com.example.telegramstorage.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/** A photo or video on this phone. */
data class LocalMedia(val uri: Uri, val name: String, val size: Long)

/** Phone copies that are safely in Telegram and can be removed, plus the space they take. */
data class FreeUpResult(val items: List<LocalMedia>, val bytes: Long) {
    val isEmpty: Boolean get() = items.isEmpty()

    companion object {
        val EMPTY = FreeUpResult(emptyList(), 0L)
    }
}

/**
 * "Free up space": finds photos and videos on this phone that are already safe in Telegram.
 *
 * A phone copy only counts as safe when all three hold:
 * 1. its exact bytes match a file this app uploaded (same SHA-256 as recorded at upload), and
 * 2. that file still exists in its Telegram channel right now (checked live, not from the cache), and
 * 3. the file is a real document/photo/video message (not a broken or empty one).
 *
 * To stay fast, only phone files whose name matches an uploaded file are hashed at all.
 * Nothing is deleted here; the screen asks the user and then uses the system's own bin.
 */
class FreeUpSpace(
    private val context: Context,
    private val repository: TelegramRepository,
) {

    /** [onProgress] gets (checked, total) while phone files are being compared. */
    suspend fun scan(onProgress: (Int, Int) -> Unit = { _, _ -> }): FreeUpResult = withContext(Dispatchers.IO) {
        val uploadedNames = repository.uploadedNamesWithHash()
        if (uploadedNames.isEmpty()) return@withContext FreeUpResult.EMPTY
        val candidates = FreeUpSpaceLogic.candidates(queryLocalMedia(), uploadedNames, { it.name }, { it.size })
            .distinctBy { it.uri }
        if (candidates.isEmpty()) return@withContext FreeUpResult.EMPTY

        val byHash = HashMap<String, MutableList<LocalMedia>>()
        candidates.forEachIndexed { index, media ->
            currentCoroutineContext().ensureActive()
            onProgress(index, candidates.size)
            sha256(media.uri)?.let { byHash.getOrPut(it) { ArrayList() } += media }
        }
        onProgress(candidates.size, candidates.size)
        if (byHash.isEmpty()) return@withContext FreeUpResult.EMPTY

        val rows = repository.uploadedByHashes(byHash.keys)
        val confirmedIds = repository.confirmedOnTelegram(rows)
        val safeHashes = rows.filter { it.id in confirmedIds }.mapNotNull { it.contentHash }.toHashSet()
        val items = FreeUpSpaceLogic.safeItems(byHash, safeHashes).distinctBy { it.uri }
        FreeUpResult(items, items.sumOf { it.size.coerceAtLeast(0L) })
    }

    private fun queryLocalMedia(): List<LocalMedia> {
        val out = ArrayList<LocalMedia>()
        val sources = listOf(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
        )
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
        )
        // Files still being written (e.g. a video recording) are never offered.
        val selection = if (Build.VERSION.SDK_INT >= 29) "${MediaStore.MediaColumns.IS_PENDING} = 0" else null
        for (base in sources) {
            runCatching {
                context.contentResolver.query(base, projection, selection, null, null)?.use { c ->
                    val idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    val sizeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                    while (c.moveToNext()) {
                        val name = c.getString(nameCol) ?: continue
                        out += LocalMedia(ContentUris.withAppendedId(base, c.getLong(idCol)), name, c.getLong(sizeCol))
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

/** The pure decisions of [FreeUpSpace], kept apart (and free of Android types) so they can be unit tested. */
internal object FreeUpSpaceLogic {

    /** Phone files worth hashing: non-empty and named like a file that is in Telegram. */
    fun <T> candidates(local: List<T>, uploadedNames: Set<String>, name: (T) -> String, size: (T) -> Long): List<T> =
        local.filter { size(it) > 0 && name(it) in uploadedNames }

    /** Only phone files whose hash is confirmed safe in Telegram. */
    fun <T> safeItems(byHash: Map<String, List<T>>, safeHashes: Set<String>): List<T> =
        byHash.filterKeys { it in safeHashes }.values.flatten()
}
