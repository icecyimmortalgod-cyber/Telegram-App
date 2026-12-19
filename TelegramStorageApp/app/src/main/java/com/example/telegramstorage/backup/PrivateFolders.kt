package com.example.telegramstorage.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.PendingUpload
import com.example.telegramstorage.scan.ScanReviewStore
import com.example.telegramstorage.upload.UploadQueue

/**
 * Phone folders marked private. They are kept apart from [FolderBackup]'s list on purpose: a private
 * folder is never walked by the normal backup, so its files cannot reach a normal channel.
 *
 * Every file in a private folder (any type) is uploaded straight to the Private channel, with no scan,
 * and its local copy is deleted once Telegram confirmed the upload. Videos that were already waiting in
 * [ScanReviewStore] from the old scan stay there until the user chooses. Folder choices live only in
 * app-private preferences on the phone.
 */
object PrivateFolders {
    private const val PREFS = "private_folders"
    private const val KEY_TREES = "trees"
    private val ALL_FILES = FolderConfig(photos = true, videos = true, other = true)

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
        // Read and write: write is needed to delete the local copy after a confirmed upload.
        runCatching {
            app.contentResolver.takePersistableUriPermission(
                tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }.recoverCatching {
            app.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.onFailure { return false }
        val current = prefs(app).getStringSet(KEY_TREES, emptySet()).orEmpty()
        if (tree.toString() in current || overlapsNormal(app, tree)) return false
        prefs(app).edit().putStringSet(KEY_TREES, current + tree.toString()).remove(watermarkKey(tree)).remove(seenKey(tree)).commit()
        FolderBackup.schedule(app)
        FolderBackup.runNow(app)
        FolderBackup.schedulePrivateScan(app, chain = false)
        return true
    }

    fun remove(ctx: Context, tree: Uri) {
        val app = ctx.applicationContext
        val rest = prefs(app).getStringSet(KEY_TREES, emptySet()).orEmpty() - tree.toString()
        prefs(app).edit().putStringSet(KEY_TREES, rest).remove(watermarkKey(tree)).remove(seenKey(tree)).remove(leftKey(tree)).commit()
        runCatching { app.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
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
     * Uploads what is new in every private folder straight to the Private channel (all file types, no
     * scan, no waiting list). Each file is remembered for deletion and removed from the phone only after
     * Telegram confirmed the private send (see [deleteAfterUpload]). Returns how many files were queued.
     */
    private fun seenKey(tree: Uri) = "seen_" + tree.toString().hashCode()
    private fun leftKey(tree: Uri) = "left_" + tree.toString().hashCode()

    /**
     * How many files in the private folders are still on the phone although they should not be: too big
     * for Telegram, a half-finished download name, or uploaded earlier but not removable (a read-only
     * folder, a refused delete). Shown in Settings so nothing private is left behind unnoticed.
     */
    fun leftOnPhone(ctx: Context): Int {
        val app = ctx.applicationContext
        return folders(app).sumOf { prefs(app).getInt(leftKey(it), 0) }
    }
    private fun sig(e: FolderEntry) = "${e.docId}|${e.size}|${e.lastModified}"

    internal suspend fun uploadNew(ctx: Context, queue: UploadQueue): Int {
        val app = ctx.applicationContext
        val p = prefs(app)
        var count = 0
        for (tree in folders(app)) {
            // Files are tracked by identity, not by a time watermark: a file moved into the folder keeps its
            // old modified date, so a watermark would skip it forever.
            val seen = p.getStringSet(seenKey(tree), emptySet()).orEmpty()
            val entries = runCatching { FolderBackup.listEntries(app, tree) }.getOrNull() ?: continue
            val now = System.currentTimeMillis()
            val chosen = entries.filter {
                FolderBackupLogic.isPrivateCandidate(it) &&
                    it.lastModified <= now - FolderBackupLogic.SETTLE_MS &&
                    sig(it) !in seen
            }.take(FolderBackupLogic.BATCH)
            // Still here although already handled earlier (delete refused or read-only) or never uploadable.
            val left = entries.count { FolderBackupLogic.isLeftBehind(it) } +
                entries.count { FolderBackupLogic.isPrivateCandidate(it) && sig(it) in seen }
            val newSeen = seen.toMutableSet()
            for (entry in chosen) {
                try {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, entry.docId)
                    markForDeletion(app, uri.toString())
                    queue.enqueue(uri, FolderBackupLogic.categoryOf(entry), PendingUpload.SOURCE_FOLDER, toPrivate = true)
                    newSeen += sig(entry)
                    count++
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    break // not marked as seen, so it is tried again next run
                }
            }
            newSeen.retainAll(entries.map(::sig).toSet()) // forget files that are gone so the set stays small
            p.edit().putStringSet(seenKey(tree), newSeen).putInt(leftKey(tree), left).apply()
        }
        return count
    }

    private const val KEY_DELETE = "delete_after_upload"

    @Synchronized
    private fun markForDeletion(ctx: Context, uri: String) {
        val cur = prefs(ctx).getStringSet(KEY_DELETE, emptySet()).orEmpty()
        prefs(ctx).edit().putStringSet(KEY_DELETE, cur + uri).apply()
    }

    /**
     * Called by the upload worker once Telegram confirmed the private send of [uri]. If the file came
     * from a private folder it is deleted from the phone. Without write access to the folder (it was
     * added read-only) the file stays; it is never uploaded twice because the folder watermark has moved on.
     * Returns true when a local copy was deleted.
     */
    @Synchronized
    fun deleteAfterUpload(ctx: Context, uri: String): Boolean {
        val app = ctx.applicationContext
        val cur = prefs(app).getStringSet(KEY_DELETE, emptySet()).orEmpty()
        if (uri !in cur) return false
        prefs(app).edit().putStringSet(KEY_DELETE, cur - uri).apply()
        return runCatching { DocumentsContract.deleteDocument(app.contentResolver, Uri.parse(uri)) }.getOrDefault(false)
    }

    /** Forget a file that will not be uploaded (failed and dropped), so it is never deleted by mistake. */
    @Synchronized
    fun cancelDeletion(ctx: Context, uri: String) {
        val app = ctx.applicationContext
        val cur = prefs(app).getStringSet(KEY_DELETE, emptySet()).orEmpty()
        if (uri in cur) prefs(app).edit().putStringSet(KEY_DELETE, cur - uri).apply()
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
                    // Private: the phone copy goes after Telegram confirmed the send, like every private-folder file.
                    if (choice == Choice.PRIVATE) markForDeletion(app, text)
                    queue.enqueue(
                        Uri.parse(text), FileCategory.VIDEOS, PendingUpload.SOURCE_FOLDER,
                        toPrivate = choice == Choice.PRIVATE,
                    )
                    done++
                } catch (e: kotlinx.coroutines.CancellationException) {
                    cancelDeletion(app, text)
                    failed += text
                    ScanReviewStore.addAll(app, failed + uris.drop(done + failed.size))
                    throw e
                } catch (e: Exception) {
                    cancelDeletion(app, text)
                    failed += text // put back on the list, never lost and never sent elsewhere
                }
            }
        }
        if (failed.isNotEmpty()) ScanReviewStore.addAll(app, failed)
        return done
    }

    enum class Choice { PRIVATE, NORMAL, SKIP }
}
