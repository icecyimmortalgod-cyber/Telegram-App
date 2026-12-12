package com.example.telegramstorage.security

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import androidx.biometric.BiometricManager
import java.util.Collections
import java.util.WeakHashMap

/**
 * The app lock. It asks for fingerprint or face, with the phone's own PIN / pattern / password as
 * the fallback ([AUTHENTICATORS]); the app stores no PIN of its own. If the phone has no screen lock
 * the app lock cannot be turned on ([canUseDeviceLock]).
 *
 * It hooks into every activity through [Application.ActivityLifecycleCallbacks], so no entry (app
 * icon, share sheet, shortcut) gets around it. "Unlocked" lives in memory only, so a cold start or a
 * killed process always asks again. Background work (uploads, auto backup) does not depend on it.
 *
 * Not locking by mistake: rotating the screen does not count as leaving, and coming back from the
 * system file picker or a permission screen is allowed some extra time ([expectReturn]).
 */
object AppLock : Application.ActivityLifecycleCallbacks {
    private const val PREFS = "app_lock"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_TIMEOUT = "timeout_s"
    private const val KEY_HIDE_PREVIEW = "hide_preview"
    private const val LEGACY_KEY_HASH = "hash" // the earlier build with its own PIN

    /** What the unlock accepts: fingerprint / face (incl. "weak" face unlock) or the phone's screen lock. */
    val AUTHENTICATORS: Int =
        BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL

    /** Choices for "Lock after", in seconds (0 = right away). Returns a defensive copy. */
    val TIMEOUTS_SECONDS: IntArray get() = LockPolicy.TIMEOUTS_SECONDS.copyOf()

    private lateinit var app: Application

    // Track only the windows that AppLock itself flagged with FLAG_SECURE so turning off
    // "Hide preview" never strips FLAG_SECURE set by Vault screens or ReleaseHubActivity (P7-01).
    private val flaggedByAppLock: MutableSet<Activity> =
        Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))

    // Read from worker threads too (notification text), hence @Volatile.
    @Volatile private var unlocked = false
    @Volatile private var lockScreenShowing = false
    @Volatile private var startedActivities = 0
    @Volatile private var leftAt = 0L // elapsedRealtime when the last activity stopped; 0 = not away
    @Volatile private var leftForExternalScreen = false
    @Volatile private var externalMark = 0L

    fun init(application: Application) {
        app = application
        migrateLegacy()
        application.registerActivityLifecycleCallbacks(this)
    }

    private fun prefs() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The earlier build had its own PIN; keep the lock on (now with the phone's screen lock) instead of dropping it silently. */
    private fun migrateLegacy() {
        val p = prefs()
        if (!p.contains(LEGACY_KEY_HASH)) return
        val oldTimeout = p.getInt(KEY_TIMEOUT, 60)
        p.edit().clear()
            .putBoolean(KEY_ENABLED, canUseDeviceLock(app))
            .putInt(KEY_TIMEOUT, when { oldTimeout <= 3 -> 0; oldTimeout >= 300 -> 300; else -> 60 })
            .putBoolean(KEY_HIDE_PREVIEW, true) // the old lock blocked the recents preview
            .apply()
    }

    // ---- Setup ---------------------------------------------------------------

    /** True if the phone has a screen lock (or enrolled biometrics) the app lock can use. */
    fun canUseDeviceLock(context: Context): Boolean =
        BiometricManager.from(context).canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

    /** True only when the OS definitively reports no device credential / biometric enrolled. */
    fun isDeviceLockRemoved(context: Context): Boolean =
        BiometricManager.from(context).canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED

    fun isEnabled(): Boolean = ::app.isInitialized && prefs().getBoolean(KEY_ENABLED, false)

    /** Turn the lock on. The caller has just had the user authenticate, so do not lock them out at once. */
    fun enable() {
        prefs().edit().putBoolean(KEY_ENABLED, true).apply()
        unlocked = true
        lockScreenShowing = false
    }

    fun disable() {
        prefs().edit().putBoolean(KEY_ENABLED, false).apply()
        unlocked = true
    }

    fun timeoutSeconds(): Int {
        if (!::app.isInitialized) return LockPolicy.DEFAULT_TIMEOUT_S
        return prefs().getInt(KEY_TIMEOUT, LockPolicy.DEFAULT_TIMEOUT_S)
            .takeIf { it in LockPolicy.TIMEOUTS_SECONDS }
            ?: LockPolicy.DEFAULT_TIMEOUT_S
    }

    fun setTimeoutSeconds(seconds: Int) = prefs().edit().putInt(KEY_TIMEOUT, seconds).apply()

    fun isHidePreview(): Boolean = ::app.isInitialized && prefs().getBoolean(KEY_HIDE_PREVIEW, false)
    fun setHidePreview(on: Boolean) = prefs().edit().putBoolean(KEY_HIDE_PREVIEW, on).apply()

    /** Apply "Hide preview in recents" to a screen that is already open. */
    fun refreshWindow(activity: Activity) = applyPreviewFlag(activity)

    // ---- Lock state ----------------------------------------------------------

    /**
     * Call right before opening a system screen the user comes back from (file picker, permission
     * screen), so that coming back is not treated as having left the app.
     */
    fun expectReturn() {
        externalMark = SystemClock.elapsedRealtime()
    }

    /** Called by the lock screen after a successful unlock. */
    internal fun markUnlocked() {
        unlocked = true
        lockScreenShowing = false
        leftAt = 0L
        leftForExternalScreen = false
    }

    internal fun lockScreenClosed() {
        lockScreenShowing = false
    }

    /**
     * True while the unlock would be asked for: the lock is on and either it was not opened yet or
     * the app has been in the background longer than "Lock after". Keeps file names out of notifications.
     */
    fun isLockedNow(): Boolean {
        if (!isEnabled()) return false
        if (!unlocked) return true
        if (startedActivities > 0 || leftAt == 0L) return false
        return LockPolicy.shouldLock(SystemClock.elapsedRealtime() - leftAt, timeoutSeconds(), leftForExternalScreen)
    }

    // ---- Activity hooks ------------------------------------------------------

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = applyPreviewFlag(activity)

    override fun onActivityStarted(activity: Activity) {
        if (startedActivities == 0) {
            if (isEnabled()) evaluateReturn()
            leftAt = 0L
            leftForExternalScreen = false
            externalMark = 0L
        }
        startedActivities++
        if (activity is LockActivity || !isEnabled()) return
        syncContentVisibility(activity)
        if (unlocked || lockScreenShowing) return
        lockScreenShowing = true
        activity.startActivity(Intent(activity, LockActivity::class.java))
    }

    override fun onActivityResumed(activity: Activity) {
        applyPreviewFlag(activity)
        if (activity !is LockActivity) syncContentVisibility(activity)
    }

    override fun onActivityStopped(activity: Activity) {
        startedActivities = (startedActivities - 1).coerceAtLeast(0)
        // A rotation stops and restarts the activity: that is not leaving the app.
        if (startedActivities == 0 && !activity.isChangingConfigurations) {
            val now = SystemClock.elapsedRealtime()
            val mark = externalMark
            externalMark = 0L // consume the one-shot mark (P7-29)
            leftForExternalScreen = LockPolicy.leftForExternalScreen(now, mark)
            leftAt = now
        }
    }

    /** Coming back from the background: lock again if the app was away long enough. */
    private fun evaluateReturn() {
        // Only disable the app lock when the OS explicitly reports NONE_ENROLLED; transient
        // hardware/update statuses must not silently disable protection (P7-22).
        if (isDeviceLockRemoved(app)) {
            disable()
            return
        }
        val away = leftAt
        if (away != 0L &&
            LockPolicy.shouldLock(SystemClock.elapsedRealtime() - away, timeoutSeconds(), leftForExternalScreen)
        ) {
            unlocked = false
        }
    }

    /**
     * Applies "Hide preview in recents": hides the window from the recent-apps list and from
     * screenshots. Only clears FLAG_SECURE on windows that AppLock itself flagged, preserving
     * Vault and ReleaseHub FLAG_SECURE protection (P7-01).
     */
    private fun applyPreviewFlag(activity: Activity) {
        val shouldFlag = isHidePreview() || activity is com.example.telegramstorage.ui.auth.LoginActivity
        if (shouldFlag) {
            val alreadySecure = (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
            if (!alreadySecure) {
                flaggedByAppLock.add(activity)
            }
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else if (flaggedByAppLock.remove(activity)) {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    /** While locked, the screen under the lock screen stays blank (no flash of content, nothing behind Back). */
    private fun syncContentVisibility(activity: Activity) {
        val hide = isEnabled() && !unlocked
        activity.window.decorView.visibility = if (hide) View.INVISIBLE else View.VISIBLE
    }

    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) {
        flaggedByAppLock.remove(activity)
    }
}
