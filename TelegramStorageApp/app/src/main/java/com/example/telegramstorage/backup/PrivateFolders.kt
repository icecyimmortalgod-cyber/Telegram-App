package com.example.telegramstorage.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.PendingUpload
import com.example.telegramstorage.scan.FrameScan
import com.example.telegramstorage.scan.ScanReviewStore
import com.example.telegramstorage.upload.UploadQueue

/**
 * Phone folders marked private. They are kept apart from [FolderBackup]'s list on purpose: a private
 * folder is never walked by the normal backup, so its files cannot reach a normal channel.
 *
 * Videos found in a private folder are not uploaded by themselves. Until the frame scan exists they
 * all wait in [ScanReviewStore] for the user's choice (Private, Normal or Skip). Other file types in a
 * private folder are ignored. Folder choices live only in app-private preferences on the phone.
 */
object PrivateFolders {
    private const val PREFS = "private_folders"
    private const val KEY_TREES = "trees"
    private val VIDEO_ONLY = FolderConfig(photos = false, videos = true, other = false)

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun watermarkKey(tree: Uri) = "wm_" + tree.toString().hashCode()

    fun folders(ctx: Context): List<Uri> =
        prefs(ctx).getStringSet(KEY_TREES, emptySet()).orEmpty().sorted().map(Uri::parse)

    fun hasAny(ctx: Context): Boolean = prefs(ctx).getStringSet(KEY_TREES, emptySet()).orEmpty().isNotEmpty()

    private fun docIdOf(tree: Uri): String? = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull()

    /** True when [docId] (a document id such as "primary:DCIM/Hidden/a.mp4") lies inside a private folder. */
    fun containsDoc(ctx: Context, docId: String): Boolean =
        folders(ctx).mapNotNull(::docIdOf).any { docId == it || docId.startsWith(it.trimEnd('/') + "/") }

    /** True when [tree] is, contains, or lies inside a private folder, or is a normal backup folder that does. */
    fun overlaps(ctx: Context, tree: Uri): Boolean {
        val id = docIdOf(tree)?.trimEnd('/') ?: return false
        return folders(ctx).mapNotNull(::docIdOf).any {
            val other = it.trimEnd('/')
            id == other || id.startsWith("$other/") || other.startsWith("$id/")
        }
    }

    /** Same check against the normal backup folders, used before a folder is marked private. */
    private fun overlapsNormal(ctx: Context, tree: Uri): Boolean {
        val id = docIdOf(tree)?.trimEnd('/') ?: return false
        return FolderBackup.folders(ctx).mapNotNull(::docIdOf).any {
            val other = it.trimEnd('/')
            id == other || id.startsWith("$other/") || other.startsWith("$id/")
        }
    }

    /** Marks [tree] (a folder picker result) private. False if it was already marked or access could not be kept. */
    fun add(ctx: Context, tree: Uri): Boolean {
        val app = ctx.applicationContext
        runCatching { app.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            .onFailure { return false }
        val current = prefs(app).getStringSet(KEY_TREES, emptySet()).orEmpty()
        if (tree.toString() in current || overlapsNormal(app, tree)) return false
        prefs(app).edit().putStringSet(KEY_TREES, current + tree.toString()).remove(watermarkKey(tree)).commit()
        FolderBackup.schedule(app)
        FolderBackup.runNow(app)
        return true
    }

    fun remove(ctx: Context, tree: Uri) {
        val app = ctx.applicationContext
        val rest = prefs(app).getStringSet(KEY_TREES, emptySet()).orEmpty() - tree.toString()
        prefs(app).edit().putStringSet(KEY_TREES, rest).remove(watermarkKey(tree)).commit()
        runCatching { app.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    /** Generic label for the folder list: the folder's own name, shown only in this screen. */
    fun label(tree: Uri): String = FolderBackup.label(tree)

    /**
     * Relative paths ("DCIM/Hidden/") of the private folders, for matching media-store rows in
     * [AutoBackup]. Only a folder the picker returned as "<volume>:<path>" can be matched this way.
     */
    fun relativePaths(ctx: Context): List<String> = folders(ctx).mapNotNull { tree ->
        runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull()
            ?.substringAfter(':', "")?.trim('/')?.takeIf { it.isNotEmpty() }?.plus("/")
    }

    /** True when a media-store relative path (API 29+) or full path (older) lies inside a private folder. */
    fun matches(relativePaths: List<String>, relativePath: String?, fullPath: String?): Boolean {
        if (relativePaths.isEmpty()) return false
        val rel = relativePath?.trimStart('/')?.lowercase()
        val full = fullPath?.lowercase()
        return relativePaths.any { p ->
            val prefix = p.lowercase()
            (rel != null && (rel + (if (rel.endsWith("/")) "" else "/")).startsWith(prefix)) ||
                (full != null && full.contains("/$prefix"))
        }
    }

    /**
     * Looks for new videos in every private folder and puts them on the waiting list. Called by the
     * folder backup run. Nothing is queued for upload here.
     */
    internal fun scan(ctx: Context) {
        val app = ctx.applicationContext
        val p = prefs(app)
        for (tree in folders(app)) {
            val watermark = p.getLong(watermarkKey(tree), 0L)
            val entries = runCatching { FolderBackup.listEntries(app, tree) }.getOrNull() ?: continue
            val chosen = FolderBackupLogic.select(entries, watermark, System.currentTimeMillis(), config = VIDEO_ONLY)
            if (chosen.isEmpty()) continue
            ScanReviewStore.addAll(
                app,
                chosen.map { DocumentsContract.buildDocumentUriUsingTree(tree, it.docId).toString() },
            )
            p.edit().putLong(watermarkKey(tree), FolderBackupLogic.nextWatermark(watermark, chosen)).apply()
        }
    }

    /**
     * Runs the frame scan over the waiting videos. Clearly private ones are queued for the Private
     * channel; everything else (not clearly private, unreadable, scan error) stays on the waiting list.
     * Does nothing until a [FrameScan.scorer] is installed. Returns how many went to Private.
     */
    suspend fun autoRoute(ctx: Context, queue: UploadQueue): Int {
        if (FrameScan.scorer == null) return 0
        val app = ctx.applicationContext
        val uris = ScanReviewStore.takeAll(app)
        val keep = ArrayList<String>()
        var routed = 0
        for ((i, text) in uris.withIndex()) {
            try {
                if (FrameScan.scan(app, Uri.parse(text)) == true) {
                    queue.enqueue(Uri.parse(text), FileCategory.VIDEOS, PendingUpload.SOURCE_FOLDER, toPrivate = true)
                    routed++
                } else {
                    keep += text
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                ScanReviewStore.addAll(app, keep + uris.drop(i)) // the one being handled included: nothing is lost
                throw e
            } catch (e: Exception) {
                keep += text
            }
        }
        ScanReviewStore.addAll(app, keep)
        return routed
    }

    /** The user chose for every waiting video at once. Returns how many were routed. */
    suspend fun resolveAll(ctx: Context, queue: UploadQueue, choice: Choice): Int {
        val app = ctx.applicationContext
        val uris = ScanReviewStore.takeAll(app)
        var done = 0
        val failed = ArrayList<String>()
        for (text in uris) {
            when (choice) {
                Choice.SKIP -> done++
                Choice.PRIVATE, Choice.NORMAL -> try {
                    queue.enqueue(
                        Uri.parse(text), FileCategory.VIDEOS, PendingUpload.SOURCE_FOLDER,
                        toPrivate = choice == Choice.PRIVATE,
                    )
                    done++
                } catch (e: kotlinx.coroutines.CancellationException) {
                    failed += text
                    ScanReviewStore.addAll(app, failed + uris.drop(done + failed.size))
                    throw e
                } catch (e: Exception) {
                    failed += text // put back on the list, never lost and never sent elsewhere
                }
            }
        }
        if (failed.isNotEmpty()) ScanReviewStore.addAll(app, failed)
        return done
    }

    enum class Choice { PRIVATE, NORMAL, SKIP }
}
