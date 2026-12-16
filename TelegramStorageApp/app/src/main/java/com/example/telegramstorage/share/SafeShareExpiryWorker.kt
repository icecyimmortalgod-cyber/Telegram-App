package com.example.telegramstorage.share

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import com.example.telegramstorage.api.AuthState
import com.example.telegramstorage.release.ReleaseMaintenanceEntryPoint
import com.example.telegramstorage.ui.linkShares
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Ends expired safe shares (deletes their copies) and schedules itself for the next expiry. */
class SafeShareExpiryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val manager = SafeShareManager(applicationContext)
        manager.sweep()
        val links = applicationContext.linkShares()
        if (links.all().any { it.isExpired(System.currentTimeMillis()) }) {
            val auth = EntryPointAccessors
                .fromApplication(applicationContext, ReleaseMaintenanceEntryPoint::class.java)
                .authService()
            auth.start()
            val state = withTimeoutOrNull(60_000L) { auth.state.first { it !is AuthState.Initializing } }
            // Retried with back-off; rescheduling here would spin while offline.
            if (state !is AuthState.Ready || !links.deleteExpired()) return Result.retry()
        }
        schedule(applicationContext)
        return Result.success()
    }

    companion object {
        private const val NAME = "safe_share_expiry_v1"

        /** Runs at the next expiry (or never, when nothing is shared). Safe to call any time. */
        fun schedule(context: Context) {
            val next = listOfNotNull(SafeShareManager(context).nextExpiry(), context.linkShares().nextExpiry())
                .minOrNull() ?: return
            val delay = (next - System.currentTimeMillis()).coerceAtLeast(0L) + 1_000L
            WorkManager.getInstance(context).enqueueUniqueWork(
                NAME,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<SafeShareExpiryWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS).build(),
            )
        }
    }
}
