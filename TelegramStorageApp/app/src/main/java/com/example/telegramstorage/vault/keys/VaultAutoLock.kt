package com.example.telegramstorage.vault.keys

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.example.telegramstorage.vault.VaultKeyManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/** How [VaultAutoLock] reaches the [VaultKeyManager] (the application class is not injected by Hilt for objects). */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface VaultAutoLockEntryPoint {
    fun vaultKeyManager(): VaultKeyManager
}

/**
 * Locks the vault immediately on screen-off or when the app has been in the background for the
 * chosen time (default 60 s). Hooks into every activity with [Application.ActivityLifecycleCallbacks],
 * like `security.AppLock`.
 */
object VaultAutoLock : Application.ActivityLifecycleCallbacks {
    private const val PREFS = "vault_auto_lock"
    private const val KEY_TIMEOUT = "timeout_s"

    /** Choices for "Lock after", in seconds (0 = right away). */
    val TIMEOUTS_SECONDS: IntArray get() = AutoLockPolicy.TIMEOUTS_SECONDS.copyOf()

    private lateinit var app: Application
    private var registered = false
    private val handler = Handler(Looper.getMainLooper())
    private val tracker = AutoLockTracker { SystemClock.elapsedRealtime() }
    private var work = 0
    private var lockDue = false
    private val lockRunnable = Runnable { lockUnlessWorking() }
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                handler.removeCallbacks(lockRunnable)
                lockNow()
            }
        }
    }

    fun init(application: Application) {
        if (registered) return
        app = application
        registered = true
        application.registerActivityLifecycleCallbacks(this)
        runCatching {
            ContextCompat.registerReceiver(
                application,
                screenOffReceiver,
                IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
    }

    fun timeoutSeconds(): Int {
        if (!::app.isInitialized) return AutoLockPolicy.DEFAULT_TIMEOUT_S
        return AutoLockPolicy.normalizeTimeout(prefs().getInt(KEY_TIMEOUT, AutoLockPolicy.DEFAULT_TIMEOUT_S))
    }

    /** Values that are not in [TIMEOUTS_SECONDS] fall back to the default. */
    fun setTimeoutSeconds(seconds: Int) {
        if (!::app.isInitialized) return
        prefs().edit().putInt(KEY_TIMEOUT, AutoLockPolicy.normalizeTimeout(seconds)).apply()
    }

    /**
     * Call right before opening a system screen the user comes back from (file picker, permission
     * screen), so that coming back is not treated as having left the app.
     */
    fun expectReturn() = tracker.expectReturn()

    /** A Vault upload is running: the inactivity lock waits for it. Call on the main thread. */
    fun beginWork() {
        work++
    }

    fun endWork() {
        work = (work - 1).coerceAtLeast(0)
        if (work == 0 && lockDue) {
            lockDue = false
            lockNow()
        }
    }

    private fun lockUnlessWorking() {
        if (work > 0) lockDue = true else lockNow()
    }

    private fun prefs() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun lockNow() {
        if (!::app.isInitialized) return
        try {
            EntryPointAccessors.fromApplication(app, VaultAutoLockEntryPoint::class.java).vaultKeyManager().lock()
        } catch (e: Exception) {
            // lock() itself never throws; this only guards the lookup.
        }
    }

    override fun onActivityStarted(activity: Activity) {
        handler.removeCallbacks(lockRunnable)
        lockDue = false
        if (tracker.onActivityStarted(timeoutSeconds())) lockUnlessWorking()
    }

    override fun onActivityStopped(activity: Activity) {
        val delayMs = tracker.onActivityStopped(activity.isChangingConfigurations, timeoutSeconds()) ?: return
        handler.removeCallbacks(lockRunnable)
        if (delayMs <= 0L) lockUnlessWorking() else handler.postDelayed(lockRunnable, delayMs)
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
