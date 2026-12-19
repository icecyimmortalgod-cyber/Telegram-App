package com.example.telegramstorage.upload

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.telegramstorage.BuildConfig
import com.example.telegramstorage.R
import com.example.telegramstorage.api.AuthService
import com.example.telegramstorage.api.AuthState
import com.example.telegramstorage.backup.AutoBackup
import com.example.telegramstorage.backup.PrivateFolders
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.PendingUpload
import com.example.telegramstorage.data.TelegramRepository
import com.example.telegramstorage.net.NetworkPolicy
import com.example.telegramstorage.release.UploadPolicy
import com.example.telegramstorage.security.AppLock
import com.example.telegramstorage.ui.auth.LoginActivity
import com.example.telegramstorage.ui.main.HomeCardEvents
import com.example.telegramstorage.ui.main.MainActivity
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

@EntryPoint
@InstallIn(SingletonComponent::class)
interface UploadEntryPoint {
    fun repository(): TelegramRepository
    fun authService(): AuthService
    fun uploadQueue(): UploadQueue
}

/**
 * Drains the persisted [UploadQueue] as a foreground (data sync) job with a progress notification,
 * so large videos keep uploading after the user leaves the screen. Up to [PARALLEL_UPLOADS] files
 * go out at the same time; the next waiting file is prepared while the others are on the wire.
 */
class UploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    @Volatile private var lastNotifiedPercent = -1
    @Volatile private var lastNotifiedName = ""
    @Volatile private var lastNotifiedAt = 0L

    override suspend fun getForegroundInfo(): ForegroundInfo =
        foregroundInfo(applicationContext, applicationContext.getString(R.string.uploading), -1)

    override suspend fun doWork(): Result {
        // Prevent overlapping runs (e.g. REPLACE overlap) from re-queuing each other's active items.
        // A just-cancelled run may need a moment to let go; waiting briefly beats a one-minute-plus backoff.
        if (!acquireRun()) {
            return Result.retry()
        }
        var foregroundActive = false
        val ctx = applicationContext
        try {
            val deps = EntryPointAccessors.fromApplication(ctx, UploadEntryPoint::class.java)
            val queue = deps.uploadQueue()
            val repo = deps.repository()
            val auth = deps.authService()

            queue.requeueInterrupted() // a previous run may have been killed mid-upload
            if (queue.peek() == null) {
                queue.sweepOrphanedInbox()
                return Result.success()
            }

            try {
                setForeground(getForegroundInfo())
                foregroundActive = true
            } catch (e: Exception) {
                // Android 12+ can refuse a foreground start from the background; carry on as a normal worker.
                if (BuildConfig.DEBUG) {
                    Log.w(TAG, "Could not start as a foreground service (${e.javaClass.simpleName}: ${e.message})")
                } else {
                    Log.w(TAG, "Could not start as a foreground service (${e.javaClass.simpleName})")
                }
            }

            auth.start()
            val state = withTimeoutOrNull(AUTH_WAIT_MS) { auth.state.first { it !is AuthState.Initializing } }
            when {
                state is AuthState.Ready -> Unit
                state is AuthState.NeedsApiCredentials ||
                    state is AuthState.WaitPhone ||
                    state is AuthState.WaitCode ||
                    state is AuthState.WaitPassword ||
                    (state is AuthState.Failed && state.canReset) -> {
                    notifyAuthRequired(ctx)
                    return Result.failure()
                }
                else -> return Result.retry()
            }

            val savedInRun = AtomicInteger(0)
            val backupPhotosSaved = AtomicInteger(0)
            val backupVideosSaved = AtomicInteger(0)
            // Every lane takes its own files from the queue; once one lane has to stop (no Wi-Fi, flood wait),
            // the others stop taking new files too.
            val stopTaking = AtomicBoolean(false)
            // Only one very large (or unknown-size) file at a time: each one is first copied into the app's cache.
            val bigFileGate = Semaphore(1)
            UploadTracker.beginRun()
            val drain = UploadDrain(
                jobs = queue,
                canUpload = { !stopTaking.get() && NetworkPolicy.canUpload(ctx) && UploadPolicy.canUpload(ctx) },
                upload = { item ->
                    val run: suspend () -> Unit = {
                        cancellable(queue, item) {
                            if (item.privateTarget == 1) {
                                // Private path: Private channel, hash ledger only, no files row, no prefetch (it would make a preview).
                                repo.uploadPrivate(
                                    Uri.parse(item.uri),
                                    onPrepared = { UploadTracker.sending(item.id) },
                                    onProgress = { percent ->
                                        UploadTracker.progress(item.id, percent)
                                        notifyOverall(ctx)
                                    },
                                )
                                return@cancellable
                            }
                            // "Back up existing": a file that is already in Telegram needs no upload (checked here, in parallel).
                            if (AutoBackup.isAlreadyBackedUp(ctx, repo, item)) return@cancellable
                            repo.upload(
                                Uri.parse(item.uri),
                                item.category,
                                // This file is ready and going on the wire: copy/hash the next queued one meanwhile.
                                onPrepared = {
                                    UploadTracker.sending(item.id)
                                    queue.peek()?.takeIf { it.privateTarget == 0 }?.let { repo.prefetch(Uri.parse(it.uri), it.category) }
                                },
                                onProgress = { percent ->
                                    UploadTracker.progress(item.id, percent)
                                    notifyOverall(ctx)
                                },
                            )
                        }
                    }
                    if (item.size <= 0L || item.size > BIG_FILE_BYTES) {
                        bigFileGate.withPermit { run() }
                    } else {
                        run()
                    }
                },
                onStart = { item ->
                    UploadTracker.preparing(item)
                    notifyOverall(ctx)
                },
                onFinish = { item, succeeded ->
                    if (succeeded && item.privateTarget == 1) {
                        // Private files are not counted anywhere: no home card, no backup totals.
                        UploadTracker.saved(item.id)
                        RemoveAfterUpload.onUploaded(ctx, item.uri) // only armed files; the user is asked later
                        // Private-folder files: delete the phone copy now that Telegram confirmed the send.
                        if (item.source == PendingUpload.SOURCE_FOLDER) PrivateFolders.deleteAfterUpload(ctx, item.uri)
                    } else if (succeeded) {
                        UploadTracker.saved(item.id)
                        savedInRun.incrementAndGet()
                        if (item.source == PendingUpload.SOURCE_BACKUP) {
                            AutoBackup.onBackupFileSaved(ctx)
                            if (item.category == FileCategory.VIDEOS) backupVideosSaved.incrementAndGet() else backupPhotosSaved.incrementAndGet()
                        }
                    } else {
                        UploadTracker.drop(item.id)
                        if (item.privateTarget == 1 && item.source == PendingUpload.SOURCE_FOLDER) PrivateFolders.cancelDeletion(ctx, item.uri)
                    }
                    notifyOverall(ctx)
                },
                log = { message, error -> Log.w(TAG, "$message (${error?.javaClass?.simpleName ?: "info"})") },
                shouldPause = { item, error ->
                    pauseRule { NetworkPolicy.isOnline(ctx) && NetworkPolicy.canUpload(ctx) }.shouldPause(item.id, error)
                },
            )
            val results = try {
                coroutineScope {
                    List(PARALLEL_UPLOADS) {
                        async {
                            drain.run().also { if (it is DrainResult.RetryLater) stopTaking.set(true) }
                        }
                    }.awaitAll()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Unexpected worker error (${e.javaClass.simpleName})")
                return Result.retry()
            } finally {
                repo.discardPrefetched() // a file prepared ahead but never reached must not keep its copy on disk
                UploadTracker.finishRun()
            }

            if (savedInRun.get() > 0) {
                HomeCardEvents.uploaded(savedInRun.get())
            }
            val failures = results.sumOf { (it as? DrainResult.Finished)?.failures ?: 0 }
            if (failures > 0) notifyFailures(ctx, failures)
            AutoBackup.onBackupRunFinished(ctx, queue, backupPhotosSaved.get(), backupVideosSaved.get())

            val hasRetry = results.any { it is DrainResult.RetryLater }
            return if (hasRetry) {
                Result.retry()
            } else {
                queue.sweepOrphanedInbox()
                Result.success()
            }
        } finally {
            if (!foregroundActive) {
                runCatching { NotificationManagerCompat.from(ctx).cancel(NOTIFICATION_ID) }
            }
            workerRunning.set(false)
        }
    }

    private suspend fun acquireRun(): Boolean {
        repeat(RUN_WAIT_TRIES) {
            if (workerRunning.compareAndSet(false, true)) return true
            delay(RUN_WAIT_STEP_MS)
        }
        return false
    }

    /**
     * Runs [block] (one upload) and stops it if the user cancels [item]. A user cancel surfaces as
     * [UploadCancelledException] (the drain then drops the file); the worker itself being stopped
     * still surfaces as a normal cancellation.
     */
    private suspend fun cancellable(queue: UploadQueue, item: PendingUpload, block: suspend () -> Unit) = coroutineScope {
        val cancelledByUser = AtomicBoolean(false)
        val work = async(start = CoroutineStart.LAZY) { block() }
        // Subscribe first, then check the row: a cancel is either seen by the row check or by the watcher.
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            queue.cancelRequests.first { it == item.id }
            cancelledByUser.set(true)
            work.cancel()
        }
        try {
            if (!queue.isQueued(item.id)) throw UploadCancelledException()
            work.await()
        } catch (e: CancellationException) {
            if (cancelledByUser.get() && coroutineContext.isActive) throw UploadCancelledException()
            throw e
        } finally {
            watcher.cancel()
        }
    }

    /** Notification text and bar for everything that is uploading at once (throttled). */
    private fun notifyOverall(ctx: Context) {
        val snap = UploadTracker.state.value
        val percent = snap?.percent ?: -1
        val name = when {
            snap == null -> ctx.getString(R.string.uploading)
            snap.activeCount > 1 -> ctx.resources.getQuantityString(R.plurals.upload_notification_files, snap.activeCount, snap.activeCount)
            else -> snap.name
        }
        val now = System.currentTimeMillis()
        if (percent == lastNotifiedPercent && name == lastNotifiedName) return
        if (percent in 0..99 && name == lastNotifiedName && now - lastNotifiedAt < 700) return
        lastNotifiedPercent = percent
        lastNotifiedName = name
        lastNotifiedAt = now
        notify(ctx, NOTIFICATION_ID, buildProgress(ctx, name, percent))
    }

    companion object {
        private const val TAG = "UploadWorker"
        private const val WORK_NAME = "upload_queue"
        private const val CHANNEL_ID = "uploads"
        private const val FAILED_CHANNEL_ID = "uploads_failures"
        private const val NOTIFICATION_ID = 4101
        private const val FAILED_NOTIFICATION_ID = 4102
        private const val AUTH_NOTIFICATION_ID = 4103
        private const val AUTH_WAIT_MS = 60_000L

        private val workerRunning = AtomicBoolean(false)

        /** Kept for the life of the process, so the per-file pause count carries over between runs. */
        @Volatile private var sharedPauseRule: UploadPauseRule? = null

        private fun pauseRule(isOnline: () -> Boolean): UploadPauseRule =
            sharedPauseRule ?: synchronized(this) {
                sharedPauseRule ?: UploadPauseRule(isOnline).also { sharedPauseRule = it }
            }
        private const val RUN_WAIT_TRIES = 30
        private const val RUN_WAIT_STEP_MS = 500L

        /** True while a run is draining the queue right now. */
        val isRunning: Boolean get() = workerRunning.get()

        /** How many files are sent at the same time. */
        const val PARALLEL_UPLOADS = 3

        /** Files above this size (or unknown size) go one at a time, because each is copied to the cache before it is sent. */
        private const val BIG_FILE_BYTES = 500L * 1024 * 1024

        /** Start (or continue) draining the queue. Safe to call any time. */
        fun schedule(ctx: Context, replace: Boolean = false) {
            val app = ctx.applicationContext
            val request = OneTimeWorkRequestBuilder<UploadWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(if (NetworkPolicy.isWifiOnly(app)) NetworkType.UNMETERED else NetworkType.CONNECTED)
                        .setRequiresCharging(UploadPolicy.chargingOnly(app))
                        .build(),
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                .build()
            // APPEND_OR_REPLACE: a run that is just finishing can't miss a file queued a moment ago.
            WorkManager.getInstance(app).enqueueUniqueWork(
                WORK_NAME,
                if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE,
                request,
            )
        }

        private fun ensureChannel(ctx: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, ctx.getString(R.string.upload_channel_name), NotificationManager.IMPORTANCE_LOW),
                )
            }
            if (nm.getNotificationChannel(FAILED_CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        FAILED_CHANNEL_ID,
                        ctx.getString(R.string.upload_failures_channel_name),
                        NotificationManager.IMPORTANCE_DEFAULT,
                    ),
                )
            }
        }

        private fun buildProgress(ctx: Context, name: String, percent: Int) = run {
            ensureChannel(ctx)
            NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_upload)
                .setContentTitle(ctx.getString(R.string.upload_notification_title))
                .setContentText(if (AppLock.isLockedNow()) ctx.getString(R.string.upload_notification_hidden) else name)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(100, percent.coerceAtLeast(0), percent < 0)
                .setContentIntent(openApp(ctx))
                .addAction(0, ctx.getString(R.string.upload_cancel), cancelIntent(ctx))
                .build()
        }

        private fun cancelIntent(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
            ctx, 1, Intent(ctx, UploadCancelReceiver::class.java).setPackage(ctx.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        fun foregroundInfo(ctx: Context, name: String, percent: Int): ForegroundInfo {
            val n = buildProgress(ctx, name, percent)
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                ForegroundInfo(NOTIFICATION_ID, n)
            }
        }

        private fun notifyFailures(ctx: Context, count: Int) {
            ensureChannel(ctx)
            val n = NotificationCompat.Builder(ctx, FAILED_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_upload)
                .setContentTitle(ctx.resources.getQuantityString(R.plurals.files_failed, count, count))
                .setContentText(ctx.getString(R.string.upload_failed_tap_retry))
                .setAutoCancel(true)
                .setContentIntent(openApp(ctx))
                .build()
            notify(ctx, FAILED_NOTIFICATION_ID, n)
        }

        private fun notifyAuthRequired(ctx: Context) {
            ensureChannel(ctx)
            val openLogin = PendingIntent.getActivity(
                ctx, 2, Intent(ctx, LoginActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val n = NotificationCompat.Builder(ctx, FAILED_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_upload)
                .setContentTitle(ctx.getString(R.string.upload_auth_required_title))
                .setContentText(ctx.getString(R.string.upload_auth_required_body))
                .setAutoCancel(true)
                .setContentIntent(openLogin)
                .build()
            notify(ctx, AUTH_NOTIFICATION_ID, n)
        }

        private fun openApp(ctx: Context): PendingIntent = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        @SuppressLint("MissingPermission")
        private fun notify(ctx: Context, id: Int, n: android.app.Notification) {
            try {
                NotificationManagerCompat.from(ctx).notify(id, n)
            } catch (e: SecurityException) {
                // POST_NOTIFICATIONS not granted: the upload still runs, just without a notification.
            }
        }
    }
}
