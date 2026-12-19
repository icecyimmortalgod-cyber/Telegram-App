package com.example.telegramstorage.upload

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.telegramstorage.R
import com.example.telegramstorage.data.TelegramRepository
import com.example.telegramstorage.ui.main.MainActivity
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException

@EntryPoint
@InstallIn(SingletonComponent::class)
interface MoveEntryPoint {
    fun repository(): TelegramRepository
}

/**
 * Moves library files to the Private channel as a foreground (data sync) job, so a long move keeps
 * running after the user leaves the screen or closes the app. Progress is published both as a
 * notification and as WorkManager progress data (see [Progress]) for the in-app indicator.
 *
 * Each file goes through [TelegramRepository.moveToPrivate], which is idempotent (the sent ledger),
 * so a retried or restarted run never uploads a file twice and never deletes before Telegram confirms.
 */
class MoveToPrivateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo = info(applicationContext, id, 0, 0, 0, -1)

    override suspend fun doWork(): Result {
        val ids = inputData.getLongArray(KEY_IDS) ?: return Result.success()
        val repo = EntryPointAccessors.fromApplication(applicationContext, MoveEntryPoint::class.java).repository()
        var done = 0
        var failed = 0
        var reason = ""
        setForeground(info(applicationContext, id, 0, ids.size, 0, -1))
        for ((index, id) in ids.withIndex()) {
            try {
                val file = repo.findById(id)
                if (file == null) {
                    done++ // already gone (moved by an earlier run)
                } else {
                    var lastPercent = -1
                    repo.moveToPrivate(file) { percent ->
                        if (percent / 5 != lastPercent / 5) {
                            lastPercent = percent
                            publish(index, ids.size, failed, percent)
                        }
                    }
                    done++
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed++
                if (reason.isEmpty()) reason = e.message.orEmpty()
            }
            publish(index + 1, ids.size, failed, 0)
        }
        // A network drop or a Telegram hiccup fails single files. Try the whole list again a few times:
        // finished files are skipped (gone from the library or in the sent ledger), so nothing uploads twice.
        if (failed > 0 && runAttemptCount < MAX_RETRIES) return Result.retry()
        notifyDone(applicationContext, done, failed)
        return Result.success(workDataOf(KEY_DONE to done, KEY_FAILED to failed, KEY_REASON to reason))
    }

    private fun publish(index: Int, total: Int, failed: Int, percent: Int) {
        setProgressAsync(workDataOf(KEY_INDEX to index, KEY_TOTAL to total, KEY_FAILED to failed, KEY_PERCENT to percent))
        setForegroundAsync(info(applicationContext, id, index, total, failed, percent))
    }

    /** Read side of the progress data, for the screen. */
    data class Progress(val index: Int, val total: Int, val failed: Int, val percent: Int) {
        companion object {
            fun from(d: Data): Progress? =
                if (d.getInt(KEY_TOTAL, 0) == 0) null
                else Progress(d.getInt(KEY_INDEX, 0), d.getInt(KEY_TOTAL, 0), d.getInt(KEY_FAILED, 0), d.getInt(KEY_PERCENT, 0))
        }
    }

    companion object {
        const val UNIQUE_NAME = "move_to_private"
        private const val MAX_RETRIES = 3
        private const val KEY_IDS = "ids"
        const val KEY_INDEX = "index"
        const val KEY_TOTAL = "total"
        const val KEY_FAILED = "failed"
        const val KEY_PERCENT = "percent"
        const val KEY_DONE = "done"
        const val KEY_REASON = "reason"
        private const val CHANNEL_ID = "moves"
        private const val NOTIFICATION_ID = 4104
        private const val DONE_NOTIFICATION_ID = 4105

        /** Queue [fileIds] behind any move already running (APPEND keeps one move at a time). */
        fun enqueue(ctx: Context, fileIds: List<Long>) {
            val request = OneTimeWorkRequestBuilder<MoveToPrivateWorker>()
                .setInputData(workDataOf(KEY_IDS to fileIds.toLongArray()))
                .addTag(UNIQUE_NAME)
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(UNIQUE_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        private fun ensureChannel(ctx: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, ctx.getString(R.string.move_channel_name), NotificationManager.IMPORTANCE_LOW),
                )
            }
        }

        private fun openApp(ctx: Context) = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        private fun info(ctx: Context, workId: java.util.UUID, index: Int, total: Int, failed: Int, percent: Int): ForegroundInfo {
            ensureChannel(ctx)
            val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_upload)
                .setContentTitle(ctx.getString(R.string.move_notification_title))
                .setContentText(
                    if (total == 0) ctx.getString(R.string.move_notification_starting)
                    else ctx.getString(R.string.move_notification_progress, (index + 1).coerceAtMost(total), total),
                )
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(100, percent.coerceAtLeast(0), percent < 0 || total == 0)
                .setContentIntent(openApp(ctx))
                .addAction(0, ctx.getString(R.string.upload_cancel), WorkManager.getInstance(ctx).createCancelPendingIntent(workId))
                .build()
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                ForegroundInfo(NOTIFICATION_ID, n)
            }
        }

        @SuppressLint("MissingPermission")
        private fun notifyDone(ctx: Context, done: Int, failed: Int) {
            ensureChannel(ctx)
            val text = if (failed == 0) ctx.resources.getQuantityString(R.plurals.selection_moved_private, done, done)
            else ctx.getString(R.string.move_done_with_failures, done, failed)
            val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_upload)
                .setContentTitle(ctx.getString(R.string.move_notification_title))
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(openApp(ctx))
                .build()
            try { NotificationManagerCompat.from(ctx).notify(DONE_NOTIFICATION_ID, n) } catch (_: SecurityException) {}
        }
    }
}
