package com.example.telegramstorage

import android.app.Application
import android.os.Looper
import android.util.Log
import com.example.telegramstorage.api.AuthService
import com.example.telegramstorage.api.AuthState
import com.example.telegramstorage.backup.AutoBackup
import com.example.telegramstorage.data.LinkShareManager
import com.example.telegramstorage.ocr.PhotoTextWorker
import com.example.telegramstorage.share.SafeShareExpiryWorker
import com.example.telegramstorage.release.ReleaseMaintenanceWorker
import com.example.telegramstorage.release.RemoteLockAgent
import com.example.telegramstorage.security.AppLock
import com.example.telegramstorage.vault.keys.VaultAutoLock
import com.example.telegramstorage.vault.panic.VaultTempFileStartup
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/** Hilt application entry point. Declared in AndroidManifest.xml. */
@HiltAndroidApp
class TelegramStorageApplication : Application() {
    @Inject lateinit var remoteLockAgent: Lazy<RemoteLockAgent>
    @Inject lateinit var authService: Lazy<AuthService>
    @Inject lateinit var linkShareManager: Lazy<LinkShareManager>
    @Inject lateinit var repository: Lazy<com.example.telegramstorage.data.TelegramRepository>
    @Inject lateinit var appScope: CoroutineScope
    @Inject lateinit var vaultPanic: Lazy<com.example.telegramstorage.vault.VaultPanic>
    @Inject lateinit var vaultOffline: Lazy<com.example.telegramstorage.vault.offline.VaultOfflineService>
    @Inject lateinit var uploadQueue: Lazy<com.example.telegramstorage.upload.UploadQueue>

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: android.app.Activity) = com.example.telegramstorage.ui.TouchFeedback.install(a)
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) = Unit
            override fun onActivityStarted(a: android.app.Activity) = Unit
            override fun onActivityPaused(a: android.app.Activity) = Unit
            override fun onActivityStopped(a: android.app.Activity) = Unit
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) = Unit
            override fun onActivityDestroyed(a: android.app.Activity) = Unit
        })
        registerActivityLifecycleCallbacks(com.example.telegramstorage.ui.LiquidBackground.Theme)
        com.example.telegramstorage.ui.haptics.HapticTouchHost.install(this) // a haptic on every real click
        com.example.telegramstorage.ui.Undo.install(this) // shows a pending "Undo" snackbar on the next screen
        // Initialize locks before starting any background observers (08-10).
        AppLock.init(this)
        VaultAutoLock.init(this)
        VaultTempFileStartup.start(this) // wipes leftover decrypted temp files off Main
        // Lazily trigger the Saved Messages remote-lock watcher after locks are armed (08-10).
        // Building it pulls in Telegram and the Vault keys, so it waits until the first screen is on its way.
        Looper.myQueue().addIdleHandler {
            remoteLockAgent.get().start()
            vaultPanic.get().register(vaultOffline.get().panicListener) // hard panic also deletes the .vd copies
            recoverSharesOnLogin()
            false
        }
        ReleaseMaintenanceWorker.schedule(this) // weekly verified checks + 30-day recycle-bin expiry
        SafeShareExpiryWorker.schedule(this) // ends expired safe shares and deletes their temporary copies
        PhotoTextWorker.schedule(this) // finds words inside photos so they can be searched (Wi-Fi + battery ok)
        if (AutoBackup.isEnabled(this) && AutoBackup.hasPermission(this)) AutoBackup.schedule(this)
        com.example.telegramstorage.backup.FolderBackup.schedule(this) // picked folders: check for new files every 15 minutes
        sweepStaleUploadCopies()
        // A queue that stopped for no Wi-Fi starts again as soon as uploads are allowed, not after a long backoff.
        com.example.telegramstorage.upload.UploadResume.start(this, appScope, uploadQueue, authService)
    }

    /** After each sign-in, finds shared channels this phone does not know about and schedules their expiry. */
    private fun recoverSharesOnLogin() {
        appScope.launch {
            authService.get().state.filter { it is AuthState.Ready }.collect {
                try {
                    linkShareManager.get().recover()
                    SafeShareExpiryWorker.schedule(this@TelegramStorageApplication)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("TelegramStorageApp", "Could not look for shared files (${e.javaClass.simpleName})")
                }
                // Photo copies the viewer downloaded whose 60 s timer never finished (app was closed).
                try {
                    repository.get().sweepViewedCopies()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("TelegramStorageApp", "Viewer copy sweep failed (${e.javaClass.simpleName})")
                }
            }
        }
    }

    /**
     * An upload works on a private copy of the file (cache/uploads/<random>/, up to 2 GB). If the
     * process is killed mid-upload that copy is never cleaned up. Judges each folder by its newest
     * file on a named daemon thread and logs failures (08-09).
     */
    private fun sweepStaleUploadCopies() {
        Thread(
            {
                try {
                    val cutoff = System.currentTimeMillis() - 10 * 60 * 1000L
                    File(cacheDir, "uploads").listFiles()?.forEach { entry ->
                        val newest = if (entry.isDirectory) {
                            entry.walkTopDown().maxOfOrNull { it.lastModified() } ?: entry.lastModified()
                        } else {
                            entry.lastModified()
                        }
                        if (newest < cutoff && !entry.deleteRecursively()) {
                            Log.w(TAG, "Failed to sweep stale upload cache entry")
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Upload cache sweep failed (${e.javaClass.simpleName})")
                }
            },
            "upload-cache-sweep",
        ).apply {
            isDaemon = true
            start()
        }
    }

    private companion object {
        const val TAG = "TelegramStorageApp"
    }
}
