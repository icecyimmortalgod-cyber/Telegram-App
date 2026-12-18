package com.example.telegramstorage.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/** A photo or video on this phone. */
data class LocalMedia(val uri: Uri, val name: String, val size: Long, val modified: Long = 0L, val folder: String? = null) {
    /** Where it came from on the phone ("Camera", "Screenshots"...), or null if the folder and name say nothing. */
    val source: String? get() = SourceTag.resolve(folder, name)
}

/** One group of removable phone copies that share a source; [tag] null = no recognisable source. */
data class FreeUpSource(val tag: String?, val count: Int, val bytes: Long)

/** Phone copies that are safely in Telegram and can be removed, plus the space they take. */
data class FreeUpResult(val items: List<LocalMedia>, val bytes: Long) {
    val isEmpty: Boolean get() = items.isEmpty()

    /** The removable files grouped by source, largest first. */
    fun sources(): List<FreeUpSource> = FreeUpSpaceLogic.bySource(items, { it.source }, { it.size })

    /** Only the files from [tag] (null = those with no recognisable source). */
    fun only(tag: String?): FreeUpResult {
        val kept = items.filter { it.source.equals(tag, ignoreCase = true) }
        return FreeUpResult(kept, kept.sumOf { it.size.coerceAtLeast(0L) })
    }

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

    private val hashPrefs by lazy { context.getSharedPreferences(HASH_PREFS, Context.MODE_PRIVATE) }

    /**
     * [onProgress] gets (checked, total) while phone files are being compared.
     * [onPartial] gets everything found safe so far after every batch, so the screen can show
     * results and enable the button without waiting for the whole scan.
     */
    suspend fun scan(
        onProgress: (Int, Int) -> Unit = { _, _ -> },
        onPartial: (FreeUpResult) -> Unit = {},
    ): FreeUpResult = withContext(Dispatchers.IO) {
        val uploadedNames = repository.uploadedNamesWithHash()
        if (uploadedNames.isEmpty()) return@withContext FreeUpResult.EMPTY
        val candidates = FreeUpSpaceLogic.candidates(queryLocalMedia(), uploadedNames, { it.name }, { it.size })
            .distinctBy { it.uri }
        if (candidates.isEmpty()) return@withContext FreeUpResult.EMPTY

        val found = ArrayList<LocalMedia>()
        var checked = 0
        for (batch in candidates.chunked(BATCH)) {
            val byHash = HashMap<String, MutableList<LocalMedia>>()
            val fresh = HashMap<String, String>()
            // Several files are read at once; files already hashed before come straight from the cache.
            val gate = Semaphore(PARALLEL)
            val hashed = coroutineScope {
                batch.map { media ->
                    async {
                        val key = cacheKey(media)
                        val cached = hashPrefs.getString(key, null)
                        val hash = cached ?: gate.withPermit { sha256(media.uri) }
                        Triple(media, key, hash to (cached == null))
                    }
                }.awaitAll()
            }
            for ((media, key, result) in hashed) {
                onProgress(checked, candidates.size)
                checked++
                val (hash, isNew) = result
                if (hash == null) continue
                if (isNew) fresh[key] = hash
                byHash.getOrPut(hash) { ArrayList() } += media
            }
            if (fresh.isNotEmpty()) {
                hashPrefs.edit().also { e -> fresh.forEach { (k, v) -> e.putString(k, v) } }.apply()
            }
            if (byHash.isEmpty()) continue

            val rows = repository.uploadedByHashes(byHash.keys)
            val confirmedIds = repository.confirmedOnTelegram(rows)
            val safeHashes = rows.filter { it.id in confirmedIds }.mapNotNull { it.contentHash }.toHashSet()
            found += FreeUpSpaceLogic.safeItems(byHash, safeHashes)
            if (found.isNotEmpty()) {
                val items = found.distinctBy { it.uri }
                onPartial(FreeUpResult(items, items.sumOf { it.size.coerceAtLeast(0L) }))
            }
        }
        onProgress(candidates.size, candidates.size)
        val items = found.distinctBy { it.uri }
        FreeUpResult(items, items.sumOf { it.size.coerceAtLeast(0L) })
    }

    /** Same phone file (same id, size and modified time) always has the same bytes, so its hash is remembered. */
    private fun cacheKey(m: LocalMedia) = "${m.uri}|${m.size}|${m.modified}"

    private fun queryLocalMedia(): List<LocalMedia> {
        val out = ArrayList<LocalMedia>()
        val sources = listOf(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
        )
        // The folder: a relative path on Android 10+, the full file path (cut to its folder below) before that.
        @Suppress("DEPRECATION")
        val folderColumn = if (Build.VERSION.SDK_INT >= 29) MediaStore.MediaColumns.RELATIVE_PATH else MediaStore.MediaColumns.DATA
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            folderColumn,
        )
        // Files still being written (e.g. a video recording) are never offered.
        val selection = if (Build.VERSION.SDK_INT >= 29) "${MediaStore.MediaColumns.IS_PENDING} = 0" else null
        for (base in sources) {
            runCatching {
                context.contentResolver.query(base, projection, selection, null, null)?.use { c ->
                    val idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    val sizeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                    val modCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                    val folderCol = c.getColumnIndex(projection[4])
                    while (c.moveToNext()) {
                        val name = c.getString(nameCol) ?: continue
                        val raw = if (folderCol >= 0) c.getString(folderCol) else null
                        val folder = if (Build.VERSION.SDK_INT >= 29) raw else raw?.substringBeforeLast('/', "")
                        out += LocalMedia(
                            ContentUris.withAppendedId(base, c.getLong(idCol)), name, c.getLong(sizeCol), c.getLong(modCol), folder,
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
        const val BUFFER_BYTES = 1024 * 1024
        const val PARALLEL = 4
        const val BATCH = 40
        const val HASH_PREFS = "free_up_hash_cache"
    }
}

/** The pure decisions of [FreeUpSpace], kept apart (and free of Android types) so they can be unit tested. */
internal object FreeUpSpaceLogic {

    /** Phone files worth hashing: non-empty and named like a file that is in Telegram. */
    fun <T> candidates(local: List<T>, uploadedNames: Set<String>, name: (T) -> String, size: (T) -> Long): List<T> =
        local.filter { size(it) > 0 && name(it) in uploadedNames }

    /** Groups [items] by [source] (case-insensitive), largest first; the group without a source goes last. */
    fun <T> bySource(items: List<T>, source: (T) -> String?, size: (T) -> Long): List<FreeUpSource> =
        items.groupBy { source(it)?.lowercase() }.values.map { group ->
            FreeUpSource(source(group.first()), group.size, group.sumOf { size(it).coerceAtLeast(0L) })
        }.sortedWith(compareBy<FreeUpSource>({ it.tag == null }, { -it.bytes }))

    /** Only phone files whose hash is confirmed safe in Telegram. */
    fun <T> safeItems(byHash: Map<String, List<T>>, safeHashes: Set<String>): List<T> =
        byHash.filterKeys { it in safeHashes }.values.flatten()
}
