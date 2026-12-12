package com.example.telegramstorage.share

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Ends expired safe shares (deletes their copies) and schedules itself for the next expiry. */
class SafeShareExpiryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val manager = SafeShareManager(applicationContext)
        manager.sweep()
        schedule(applicationContext)
        return Result.success()
    }

    companion object {
        private const val NAME = "safe_share_expiry_v1"

        /** Runs at the next expiry (or never, when nothing is shared). Safe to call any time. */
        fun schedule(context: Context) {
            val next = SafeShareManager(context).nextExpiry() ?: return
            val delay = (next - System.currentTimeMillis()).coerceAtLeast(0L) + 1_000L
            WorkManager.getInstance(context).enqueueUniqueWork(
                NAME,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<SafeShareExpiryWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS).build(),
            )
        }
    }
}
