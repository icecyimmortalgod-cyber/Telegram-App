package com.example.telegramstorage.upload

import android.os.SystemClock
import android.content.Context
import com.example.telegramstorage.widget.BackupWidget
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.example.telegramstorage.R
import com.example.telegramstorage.api.TdError
import com.example.telegramstorage.data.AppDatabase
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.FileNames
import com.example.telegramstorage.data.FileStatus
import com.example.telegramstorage.data.PendingUpload
import com.example.telegramstorage.ui.UiText
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persisted upload queue. Rows live in Room (QUEUED / UPLOADING / FAILED), so an upload survives
 * leaving the screen and the app being killed; [UploadWorker] drains it in a foreground service.
 */
@Singleton
class UploadQueue @Inject constructor(
    database: AppDatabase,
    @ApplicationContext private val context: Context,
) : UploadJobs {
    private val dao = database.pendingUploadDao()

    private val recentEnqueues = IdempotencyGuard(windowMs = 2_000L)

    val failedCount: Flow<Int> = dao.failedCount()
    val activeCount: Flow<Int> = dao.activeCount()

    /** Waiting and running files (oldest first) and failed files, for the upload queue sheet. */
    val activeItems: Flow<List<PendingUpload>> = dao.observeActive()
    val failedItems: Flow<List<PendingUpload>> = dao.observeFailed()

    /**
     * Queue [uri] and make sure the worker is running. Re-queueing a failed file retries it.
     *
     * Files shared from another app (share sheet) only come with a temporary read grant that can be
     * gone by the time the worker runs. With [copyIfGrantIsTemporary] such a file is copied into the
     * app's private inbox first (deleted again when the upload completes or is dismissed).
     */
    suspend fun enqueue(
        uri: Uri,
        category: FileCategory,
        source: String = PendingUpload.SOURCE_MANUAL,
        copyIfGrantIsTemporary: Boolean = false,
        /** Goes to the Private channel: no files-table row, generic name everywhere (see PrivateUploader). */
        toPrivate: Boolean = false,
    ) = withContext(Dispatchers.IO) {
        // Idempotent: the same file queued twice within 2 s (double tap, share sheet firing twice) is queued once.
        if (!recentEnqueues.tryAcquire(uri.toString(), SystemClock.elapsedRealtime())) return@withContext
        requireAllowedUploadUri(uri, context.packageName)
        var queued = uri
        var tookGrant = false
        val persisted = try {
            val limit = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) MAX_GRANTS_API_30 else MAX_GRANTS_LEGACY
            val alreadyHeld = context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
            if (alreadyHeld) {
                true
            } else if (context.contentResolver.persistedUriPermissions.size < limit) {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                tookGrant = true
                true
            } else {
                false
            }
        } catch (ignored: Exception) {
            // Not every provider offers persistable grants (e.g. MediaStore, covered by the media permission).
            false
        }
        var copiedToInbox = false
        if (!persisted && copyIfGrantIsTemporary) {
            queued = copyToInbox(uri)
            copiedToInbox = true
        }
        try {
            val (realName, size) = describe(queued)
            // A private item never keeps its real name in the queue: every screen and notification shows generic text.
            val name = if (toPrivate) PRIVATE_DISPLAY_NAME else realName
            dao.upsert(
                PendingUpload(
                    uri = queued.toString(), category = category, displayName = name, size = size, source = source,
                    privateTarget = if (toPrivate) 1 else 0,
                ),
            )
        } catch (e: Throwable) {
            if (copiedToInbox || tookGrant) releaseGrant(queued.toString())
            throw e
        }
        UploadWorker.schedule(context)
        refreshWidget()
    }

    /** Copy a shared file to filesDir/shared_inbox/<random>/<name> and return a FileProvider Uri for it. */
    private suspend fun copyToInbox(uri: Uri): Uri = withContext(Dispatchers.IO) {
        val (name, _) = describe(uri)
        val dir = File(context.filesDir, "$INBOX/${UUID.randomUUID()}").apply { mkdirs() }
        val out = File(dir, name)
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw TdError(-1, "Cannot read the shared file", UiText.of(R.string.error_cannot_read_shared_file))
            input.use { src -> out.outputStream().use { dst -> src.copyTo(dst, 256 * 1024) } }
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw e
        }
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", out)
    }

    /** Remember a file that could not be uploaded, so the user can see it and retry. */
    suspend fun recordFailure(uri: Uri, category: FileCategory, error: String, source: String) = withContext(Dispatchers.IO) {
        val (name, size) = describe(uri)
        dao.upsert(
            PendingUpload(
                uri = uri.toString(), category = category, displayName = name, size = size,
                status = FileStatus.FAILED, source = source, error = error,
            ),
        )
        refreshWidget()
    }

    /** Put every failed file back in the queue. Returns how many were retried. */
    suspend fun retryFailed(): Int = withContext(Dispatchers.IO) {
        val n = dao.retryFailed()
        if (n > 0) UploadWorker.schedule(context)
        refreshWidget()
        n
    }

    private val _cancelRequests = MutableSharedFlow<Long>(extraBufferCapacity = 64)

    /** Ids of queue rows the user cancelled; the worker stops the matching running upload. */
    val cancelRequests: SharedFlow<Long> = _cancelRequests

    /**
     * Cancel every waiting and running upload. Waiting ones are simply removed; the running one is
     * stopped by the worker (its half-sent Telegram message is deleted, see sendAndAwaitDelivery).
     * Returns how many uploads were cancelled.
     */
    suspend fun cancelAll(): Int = withContext(Dispatchers.IO) {
        val items = dao.active()
        if (items.isEmpty()) return@withContext 0
        dao.deleteByIds(items.map { it.id }) // gone from the queue first, so the worker cannot start them any more
        for (item in items) {
            releaseGrant(item.uri)
            _cancelRequests.emit(item.id)
        }
        refreshWidget()
        items.size
    }

    /** Cancel one waiting or running upload (a running one is stopped by the worker). */
    suspend fun cancel(id: Long) = withContext(Dispatchers.IO) {
        val item = dao.byId(id) ?: return@withContext
        if (item.status == FileStatus.FAILED) return@withContext
        dao.delete(item.id) // gone from the queue first, so the worker cannot start it any more
        releaseGrant(item.uri)
        _cancelRequests.emit(item.id)
        refreshWidget()
    }

    /** How many auto-backup files are still waiting or uploading. */
    suspend fun activeBackupCount(): Int = dao.activeBackupCount()

    /** Auto backup was turned off: drop the backup files that have not started yet. Returns how many. */
    suspend fun cancelQueuedBackup(): Int = withContext(Dispatchers.IO) {
        val items = dao.queuedBackup()
        if (items.isEmpty()) return@withContext 0
        dao.deleteByIds(items.map { it.id })
        items.forEach { releaseGrant(it.uri) }
        refreshWidget()
        items.size
    }

    /** True while the queue still has row [id] (false once the user cancelled it). */
    suspend fun isQueued(id: Long): Boolean = dao.count(id) > 0

    /** Forget the failed files (e.g. the photo was deleted). */
    suspend fun dismissFailed() = withContext(Dispatchers.IO) {
        dao.failed().forEach { releaseGrant(it.uri) }
        dao.deleteFailed()
        refreshWidget()
    }

    /** Delete leftover shared-inbox folders that are no longer referenced by any row in the queue. */
    suspend fun sweepOrphanedInbox() = withContext(Dispatchers.IO) {
        val inboxRoot = File(context.filesDir, INBOX)
        val children = inboxRoot.listFiles() ?: return@withContext
        val referenced = (dao.active() + dao.failed())
            .mapNotNull { stagedInboxId(it.uri, context.packageName) }
            .toHashSet()
        for (child in children) {
            if (child.isDirectory && child.name !in referenced) {
                child.deleteRecursively()
            }
        }
    }

    // ---- used by UploadWorker ----------------------------------------------

    /** The next waiting file, without taking it (used to prepare it ahead of its turn). */
    suspend fun peek(): PendingUpload? = dao.nextQueued()

    override suspend fun hasQueued(): Boolean = dao.nextQueued() != null

    private val claimLock = Mutex()

    /**
     * Takes the next waiting file and marks it as uploading in one step, so several upload lanes
     * running at once never pick the same file.
     */
    override suspend fun next(): PendingUpload? = claimLock.withLock {
        while (true) {
            val candidate = dao.nextQueued() ?: return@withLock null
            if (dao.claim(candidate.id) == 1) return@withLock candidate
        }
        @Suppress("UNREACHABLE_CODE")
        null
    }

    suspend fun requeueInterrupted() = dao.requeueInterrupted()

    override suspend fun markUploading(item: PendingUpload) = dao.setStatus(item.id, FileStatus.UPLOADING, null)

    override suspend fun requeue(item: PendingUpload) = dao.setStatus(item.id, FileStatus.QUEUED, null)

    override suspend fun markFailed(item: PendingUpload, error: String) {
        dao.setStatus(item.id, FileStatus.FAILED, error)
        refreshWidget()
    }

    override suspend fun discard(item: PendingUpload) {
        dao.delete(item.id)
        releaseGrant(item.uri)
        refreshWidget()
    }

    override suspend fun complete(item: PendingUpload) {
        dao.delete(item.id)
        releaseGrant(item.uri)
        refreshWidget()
    }

    /** Keeps the home-screen widget's "waiting / failed / all safe" status current. */
    private fun refreshWidget() = BackupWidget.refresh(context)

    private fun releaseGrant(uri: String) {
        // A copy staged by copyToInbox lives in its own folder under filesDir/shared_inbox/.
        stagedInboxId(uri, context.packageName)?.let { id ->
            File(context.filesDir, "$INBOX/$id").deleteRecursively()
            return
        }
        try {
            context.contentResolver.releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (ignored: Exception) {
        }
    }

    private companion object {
        const val INBOX = INBOX_DIR
        const val MAX_GRANTS_LEGACY = 100
        const val MAX_GRANTS_API_30 = 480
    }

    private fun describe(uri: Uri): Pair<String, Long> {
        var name: String? = null
        var size = -1L
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) {
                        name = c.getString(0)
                        if (!c.isNull(1)) size = c.getLong(1)
                    }
                }
        } catch (ignored: Exception) {
        }
        return FileNames.sanitize(name ?: uri.lastPathSegment) to size
    }
}

internal const val INBOX_DIR = "shared_inbox"

/** What the queue sheet, the progress state and notifications call a private file. */
internal const val PRIVATE_DISPLAY_NAME = "File"

/**
 * Rejects non-content URIs (such as file:// pointers to private app data) and external references
 * to this app's own FileProvider authority.
 */
internal fun requireAllowedUploadUri(uri: Uri, packageName: String) {
    val scheme = uri.scheme?.lowercase()
    if (scheme != "content") {
        throw TdError(-1, "Unsupported upload URI scheme", UiText.of(R.string.error_cannot_open_file))
    }
    val authority = uri.authority?.lowercase()
    val ownProvider = "$packageName.fileprovider".lowercase()
    if (authority == ownProvider && stagedInboxId(uri.toString(), packageName) == null) {
        throw TdError(-1, "Cannot upload internal app file", UiText.of(R.string.error_cannot_open_file))
    }
}

/**
 * If [uri] is a FileProvider Uri of a file that [UploadQueue.enqueue] copied into the inbox
 * (`content://<package>.fileprovider/<provider-name>/shared_inbox/<random>/<file>`), the random
 * folder name; otherwise null. Only a folder name made of hex digits and dashes (a UUID) is
 * accepted, so a malformed Uri can never point the cleanup outside the inbox.
 */
internal fun stagedInboxId(uri: String, packageName: String): String? {
    val prefix = "content://$packageName.fileprovider/"
    if (!uri.startsWith(prefix)) return null
    val segments = uri.removePrefix(prefix).split('/').filter { it.isNotEmpty() }
    if (segments.size < 4 || segments[1] != INBOX_DIR) return null
    return segments[2].takeIf { Regex("[0-9a-fA-F-]{36}").matches(it) }
}
