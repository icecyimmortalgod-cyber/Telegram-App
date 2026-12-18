package com.example.telegramstorage.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.PendingUpload
import com.example.telegramstorage.net.NetworkPolicy
import com.example.telegramstorage.release.UploadPolicy
import dagger.hilt.android.EntryPointAccessors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Backs up folders the user picked (WhatsApp media, Downloads, scans, ...), any file type.
 *
 * Folders are chosen with Android's folder picker, so the app only sees what the user allowed. Every 15 minutes
 * (and right after a folder is added) new or changed files are handed to the normal upload queue, which skips
 * files already in Telegram by content. Each file gets a source tag from its folder (see SourceTag).
 */
object FolderBackup {
    private const val TAG = "FolderBackup"
    private const val PREFS = "folder_backup"
    private const val KEY_TREES = "trees"
    private const val PERIODIC_WORK = "folder_backup_periodic"
    private const val NOW_WORK = "folder_backup_now"
    private const val MAX_DEPTH = 10
    private const val MAX_ENTRIES = 50_000

    private val lock = Mutex()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Picked folders (tree URIs), in the order they were added. */
    fun folders(ctx: Context): List<Uri> =
        prefs(ctx).getStringSet(KEY_TREES, emptySet()).orEmpty().sorted().map(Uri::parse)

    /** Remembers [tree] (the result of the folder picker) and starts a first run. Returns false if it was already there. */
    fun add(ctx: Context, tree: Uri): Boolean {
        val app = ctx.applicationContext
        runCatching {
            app.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.onFailure { Log.w(TAG, "Could not keep access to the folder (${it.javaClass.simpleName})"); return false }
        val current = prefs(app).getStringSet(KEY_TREES, emptySet()).orEmpty()
        if (tree.toString() in current) return false
        prefs(app).edit().putStringSet(KEY_TREES, current + tree.toString()).remove(watermarkKey(tree)).apply()
        schedule(app)
        runNow(app)
        return true
    }

    fun remove(ctx: Context, tree: Uri) {
        val app = ctx.applicationContext
        val rest = prefs(app).getStringSet(KEY_TREES, emptySet()).orEmpty() - tree.toString()
        prefs(app).edit().putStringSet(KEY_TREES, rest).remove(watermarkKey(tree)).apply()
        runCatching { app.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        if (rest.isEmpty()) WorkManager.getInstance(app).cancelUniqueWork(PERIODIC_WORK)
    }

    /** "Download/Snapchat" for display; falls back to the last path part of the folder id. */
    fun label(tree: Uri): String =
        runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull()
            ?.substringAfter(':', "")?.ifEmpty { null } ?: "Internal storage"

    private fun watermarkKey(tree: Uri) = "wm_" + tree.toString().hashCode()

    private fun constraints(ctx: Context) = Constraints.Builder()
        .setRequiredNetworkType(if (NetworkPolicy.isWifiOnly(ctx)) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresCharging(UploadPolicy.chargingOnly(ctx))
        .build()

    /** Make sure the 15-minute check is scheduled when at least one folder is chosen (safe to call repeatedly). */
    fun schedule(ctx: Context) {
        val app = ctx.applicationContext
        if (folders(app).isEmpty()) return
        val request = PeriodicWorkRequestBuilder<FolderBackupWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints(app)).build()
        WorkManager.getInstance(app).enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    fun runNow(ctx: Context) {
        val request = OneTimeWorkRequestBuilder<FolderBackupWorker>().setConstraints(constraints(ctx.applicationContext)).build()
        WorkManager.getInstance(ctx.applicationContext).enqueueUniqueWork(NOW_WORK, ExistingWorkPolicy.REPLACE, request)
    }

    /** Queue what is new in every chosen folder. Returns how many files were queued. */
    suspend fun runOnce(ctx: Context): Int = lock.withLock {
        val app = ctx.applicationContext
        if (!NetworkPolicy.canUpload(app)) return@withLock 0
        val queue = EntryPointAccessors.fromApplication(app, BackupEntryPoint::class.java).uploadQueue()
        var count = 0
        for (tree in folders(app)) {
            val p = prefs(app)
            val watermark = p.getLong(watermarkKey(tree), 0L)
            val entries = try {
                list(app, tree)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not read a folder (${e.javaClass.simpleName})")
                continue
            }
            val chosen = FolderBackupLogic.select(entries, watermark, System.currentTimeMillis())
            val queued = ArrayList<FolderEntry>()
            for (entry in chosen) {
                try {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, entry.docId)
                    queue.enqueue(uri, categoryOf(entry), PendingUpload.SOURCE_FOLDER)
                    queued += entry
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Could not queue a file (${e.javaClass.simpleName})")
                    break // keep the watermark before this file so it is tried again next run
                }
            }
            p.edit().putLong(watermarkKey(tree), FolderBackupLogic.nextWatermark(watermark, queued)).apply()
            count += queued.size
        }
        count
    }

    private fun categoryOf(e: FolderEntry): FileCategory {
        val byMime = FileCategory.fromMimeType(e.mime)
        return if (byMime == FileCategory.OTHER || e.mime == "application/octet-stream") FileCategory.fromExtension(e.name) else byMime
    }

    /** Every file under [tree], walking sub-folders. */
    private fun list(ctx: Context, tree: Uri): List<FolderEntry> {
        val out = ArrayList<FolderEntry>()
        fun walk(parentId: String, depth: Int) {
            if (depth > MAX_DEPTH || out.size >= MAX_ENTRIES) return
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
            val subFolders = ArrayList<String>()
            ctx.contentResolver.query(
                children,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                ),
                null, null, null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val e = FolderEntry(
                        docId = c.getString(0), name = c.getString(1).orEmpty(), mime = c.getString(2).orEmpty(),
                        size = if (c.isNull(3)) 0L else c.getLong(3), lastModified = if (c.isNull(4)) 0L else c.getLong(4),
                    )
                    if (e.mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (!e.name.startsWith(".")) subFolders += e.docId
                    } else {
                        out += e
                    }
                }
            }
            subFolders.forEach { walk(it, depth + 1) }
        }
        walk(DocumentsContract.getTreeDocumentId(tree), 0)
        return out
    }
}

class FolderBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return try {
            FolderBackup.runOnce(applicationContext)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("FolderBackup", "Run failed (${e.javaClass.simpleName})")
            Result.retry()
        }
    }
}
