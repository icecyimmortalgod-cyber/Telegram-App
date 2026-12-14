package com.example.telegramstorage.vault.keys

/**
 * When the vault locks itself after the app went to the background. Pure Kotlin (times are passed
 * in), like `security.LockPolicy`, so it is unit tested directly.
 */
internal object AutoLockPolicy {
    /** Choices for "Lock after", in seconds. 0 = as soon as the app is in the background. */
    val TIMEOUTS_SECONDS = intArrayOf(0, 30, 60, 300)
    const val DEFAULT_TIMEOUT_S = 300

    /**
     * Leaving for the system file picker or a permission screen is not "leaving the app". If the app
     * went to the background within [EXTERNAL_MARK_WINDOW_MS] after such a screen was announced, the
     * vault is allowed to stay open up to [EXTERNAL_GRACE_MS] even when "Lock after" is shorter.
     */
    const val EXTERNAL_MARK_WINDOW_MS = 10_000L
    const val EXTERNAL_GRACE_MS = 2 * 60_000L

    /** [seconds] if it is one of the offered choices, otherwise the default. */
    fun normalizeTimeout(seconds: Int): Int = if (seconds in TIMEOUTS_SECONDS) seconds else DEFAULT_TIMEOUT_S

    /** True if the app went to the background right after [markAt] (no mark: [markAt] is null). */
    fun leftForExternalScreen(leftAt: Long, markAt: Long?): Boolean =
        markAt != null && leftAt - markAt in 0..EXTERNAL_MARK_WINDOW_MS

    /** How long the app may stay in the background before the vault must lock. */
    fun limitMs(timeoutSeconds: Int, leftForExternalScreen: Boolean): Long {
        val limit = normalizeTimeout(timeoutSeconds) * 1000L
        return if (leftForExternalScreen) maxOf(limit, EXTERNAL_GRACE_MS) else limit
    }

    /** True if the vault must lock now, given the app has been away for [awayMs]. */
    fun shouldLock(awayMs: Long, timeoutSeconds: Int, leftForExternalScreen: Boolean): Boolean =
        awayMs >= limitMs(timeoutSeconds, leftForExternalScreen)
}

/**
 * Follows activities starting and stopping and tells the caller what to do. No android.* types and an
 * injected clock, so the whole sequence (rotation, picker round trip, long absence) is unit tested.
 */
internal class AutoLockTracker(private val clock: () -> Long) {
    private var started = 0
    private var away = false
    private var leftAt = 0L
    private var leftForExternal = false
    private var externalMark: Long? = null

    /** Call right before opening a system screen the user comes back from (file picker, permission screen). */
    fun expectReturn() {
        externalMark = clock()
    }

    /**
     * An activity started. Returns true if the app is coming back after being away at least as long as
     * the limit, so the vault must lock now (the timer may not have run, for example in deep sleep).
     */
    fun onActivityStarted(timeoutSeconds: Int): Boolean {
        var lockNow = false
        if (started == 0 && away) {
            lockNow = AutoLockPolicy.shouldLock(clock() - leftAt, timeoutSeconds, leftForExternal)
            away = false
        }
        started++
        return lockNow
    }

    /**
     * An activity stopped. Returns the delay in ms after which the vault must lock if the app is still
     * in the background by then, or null if nothing should be scheduled (another activity is still
     * started, or this was a rotation, which is not leaving the app).
     */
    fun onActivityStopped(changingConfigurations: Boolean, timeoutSeconds: Int): Long? {
        started = (started - 1).coerceAtLeast(0)
        if (started != 0 || changingConfigurations) return null
        val now = clock()
        leftForExternal = AutoLockPolicy.leftForExternalScreen(now, externalMark)
        externalMark = null
        leftAt = now
        away = true
        return AutoLockPolicy.limitMs(timeoutSeconds, leftForExternal)
    }
}
