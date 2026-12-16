package com.example.telegramstorage.upload

import android.app.Application
import android.util.Log
import com.example.telegramstorage.api.AuthService
import com.example.telegramstorage.net.NetworkPolicy
import com.example.telegramstorage.release.UploadPolicy
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

/**
 * Starts the queue again the moment uploads are allowed again (Wi-Fi back, charger plugged in, any network back).
 *
 * Without this, a run that stopped for "no Wi-Fi" sits in WorkManager's retry backoff (1 minute, then doubling),
 * so the app showed "Preparing" and sent nothing for a long time after the connection returned.
 */
object UploadResume {
    private const val TAG = "UploadResume"

    /** Wait for the connection to settle, so a flapping Wi-Fi does not restart the queue several times. */
    private const val SETTLE_MS = 1_500L

    @OptIn(FlowPreview::class)
    fun start(app: Application, scope: CoroutineScope, queue: Lazy<UploadQueue>, auth: Lazy<AuthService>) {
        scope.launch {
            merge(
                NetworkPolicy.wifiFlow(app).filter { it }.map { },
                UploadPolicy.chargingFlow(app).filter { it }.map { },
                NetworkPolicy.networkAvailableFlow(app),
            ).debounce(SETTLE_MS).collect {
                try {
                    // A run that is going keeps going; only a sleeping or finished one needs the nudge.
                    if (!NetworkPolicy.canUpload(app) || UploadWorker.isRunning || !queue.get().hasQueued()) return@collect
                    val kind = NetworkPolicy.currentKind(app)
                    auth.get().notifyNetworkType(connected = kind != NetworkPolicy.Kind.NONE, wifi = kind == NetworkPolicy.Kind.WIFI)
                    UploadWorker.schedule(app, replace = true) // REPLACE skips the retry backoff
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Could not resume uploads (${e.javaClass.simpleName})")
                }
            }
        }
    }
}
