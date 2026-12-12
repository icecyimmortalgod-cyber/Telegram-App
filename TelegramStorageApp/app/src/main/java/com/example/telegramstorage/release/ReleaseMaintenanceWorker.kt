package com.example.telegramstorage.release

import android.content.Context
import android.os.SystemClock
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.telegramstorage.api.AuthService
import com.example.telegramstorage.api.AuthState
import com.example.telegramstorage.data.TelegramRepository
import com.example.telegramstorage.data.TelegramRepository.VerificationResult
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ReleaseMaintenanceEntryPoint {
    fun authService(): AuthService
    fun repository(): TelegramRepository
    fun recycleBin(): RecycleBinStore
    fun metadata(): LibraryMetadataStore
}

/** Weekly integrity re-checks and 30-day recycle-bin expiry. Runs only on charging, unmetered Wi-Fi. */
class ReleaseMaintenanceWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val deps = EntryPointAccessors.fromApplication(applicationContext, ReleaseMaintenanceEntryPoint::class.java)
        val auth = deps.authService()
        val repo = deps.repository()
        val metadata = deps.metadata()
        val bin = deps.recycleBin()

        // Start TDLib and wait for AuthState.Ready before making any Telegram requests (P7-03).
        auth.start()
        val authState = withTimeoutOrNull(AUTH_WAIT_MS) { auth.state.first { it !is AuthState.Initializing } }
        if (authState !is AuthState.Ready) return Result.retry()

        val deadline = SystemClock.elapsedRealtime() + TOTAL_RUN_BUDGET_MS
        return try {
            // 1. Purge expired recycle-bin entries first so slow downloads can never starve expiry (P7-20).
            bin.expired().forEach { item ->
                if (SystemClock.elapsedRealtime() >= deadline) return@forEach
                try {
                    withTimeoutOrNull(PER_FILE_BUDGET_MS) {
                        repo.deleteFile(item.file)
                        bin.remove(item.file.id)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Keep the bin entry until Telegram confirms deletion.
                }
            }

            // 2. Verify up to 20 stale files within a bounded per-file and total time budget (P7-17, P7-20).
            val staleBefore = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
            val candidates = repo.allFiles().first().asSequence()
                .filter { it.contentHash != null && (metadata.checkedAt(it.id) ?: 0L) < staleBefore }
                .take(MAX_FILES_PER_RUN)
                .toList()

            for (file in candidates) {
                if (SystemClock.elapsedRealtime() >= deadline) break
                try {
                    val outcome = withTimeoutOrNull(PER_FILE_BUDGET_MS) {
                        repo.verifyRemoteFileResult(file)
                    } ?: continue // timed out: leave unchecked for a future run instead of starving others
                    when (outcome) {
                        VerificationResult.VERIFIED -> metadata.markVerified(file.id)
                        VerificationResult.MISMATCH -> metadata.markUnverified(file.id)
                        VerificationResult.NOT_VERIFIABLE -> metadata.markChecked(file.id)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Do NOT stamp markChecked on transient errors (P7-03); leave for next run.
                }
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        private const val AUTH_WAIT_MS = 60_000L
        private const val PER_FILE_BUDGET_MS = 90_000L
        private const val TOTAL_RUN_BUDGET_MS = 7 * 60_000L
        private const val MAX_FILES_PER_RUN = 20

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<ReleaseMaintenanceWorker>(7, TimeUnit.DAYS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.UNMETERED)
                        .setRequiresCharging(true)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "release_maintenance_v1", ExistingPeriodicWorkPolicy.KEEP, request,
            )
        }
    }
}
