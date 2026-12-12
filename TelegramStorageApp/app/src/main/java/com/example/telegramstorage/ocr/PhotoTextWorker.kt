package com.example.telegramstorage.ocr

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
interface PhotoTextEntryPoint {
    fun authService(): AuthService
    fun repository(): TelegramRepository
}

/**
 * Reads the words inside photos in the background so a search for a word finds the photo.
 * Newest photos first, a small batch per run, only on unmetered Wi-Fi with the battery not low
 * (a photo that is not on the phone has to be fetched from Telegram first). The words are
 * kept in the app's encrypted local database; no photo leaves the phone.
 */
class PhotoTextWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val deps = EntryPointAccessors.fromApplication(applicationContext, PhotoTextEntryPoint::class.java)
        val auth = deps.authService()
        val repo = deps.repository()

        val waiting = repo.photosWaitingForText(MAX_PHOTOS_PER_RUN)
        if (waiting.isEmpty()) return Result.success()

        auth.start()
        val authState = withTimeoutOrNull(AUTH_WAIT_MS) { auth.state.first { it !is AuthState.Initializing } }
        if (authState !is AuthState.Ready) return Result.retry()

        val reader = PhotoText()
        val deadline = SystemClock.elapsedRealtime() + TOTAL_RUN_BUDGET_MS
        return try {
            for (photo in waiting) {
                if (SystemClock.elapsedRealtime() >= deadline) break
                try {
                    val outcome = withTimeoutOrNull(PER_PHOTO_BUDGET_MS) {
                        reader.read(repo.fetchForViewing(photo))
                    } ?: continue // too slow: leave it for a later run
                    when (outcome) {
                        is PhotoTextResult.Found -> repo.saveTextOfPhoto(photo.id, outcome.text)
                        PhotoTextResult.Unreadable -> repo.saveTextOfPhoto(photo.id, "")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // A failed download or recognition is not stamped as scanned; it is tried again next run.
                }
            }
            // More photos waiting: run again soon instead of waiting a whole period.
            if (repo.countPhotosWaitingForText() > 0) Result.retry() else Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        private const val AUTH_WAIT_MS = 60_000L
        private const val PER_PHOTO_BUDGET_MS = 90_000L
        private const val TOTAL_RUN_BUDGET_MS = 7 * 60_000L
        private const val MAX_PHOTOS_PER_RUN = 40

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<PhotoTextWorker>(12, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.UNMETERED)
                        .setRequiresBatteryNotLow(true)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "photo_text_v1", ExistingPeriodicWorkPolicy.KEEP, request,
            )
        }
    }
}
