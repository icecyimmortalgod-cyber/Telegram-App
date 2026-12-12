package com.example.telegramstorage.security

/**
 * When the app lock asks again. Pure Kotlin (times are passed in), so it is unit tested directly;
 * [AppLock] feeds it the real clock.
 */
internal object LockPolicy {
    /** Choices for "Lock after", in seconds. 0 = right away. */
    val TIMEOUTS_SECONDS = intArrayOf(0, 30, 60, 300)
    const val DEFAULT_TIMEOUT_S = 60

    /**
     * Leaving for the system file picker or a permission screen is not "leaving the app". If the app
     * went to the background within this long after such a screen was opened, coming back is allowed
     * to take up to [EXTERNAL_GRACE_MS] even when "Lock after" is shorter (e.g. "right away").
     */
    const val EXTERNAL_MARK_WINDOW_MS = 10_000L
    const val EXTERNAL_GRACE_MS = 2 * 60_000L

    /** True if the app went to the background right after [markAt] (0 = never marked). */
    fun leftForExternalScreen(leftAt: Long, markAt: Long): Boolean =
        markAt != 0L && leftAt - markAt in 0..EXTERNAL_MARK_WINDOW_MS

    /** True if coming back after [awayMs] must ask for the unlock again. */
    fun shouldLock(awayMs: Long, timeoutSeconds: Int, leftForExternalScreen: Boolean): Boolean {
        val limit = timeoutSeconds * 1000L
        val allowed = if (leftForExternalScreen) maxOf(limit, EXTERNAL_GRACE_MS) else limit
        return awayMs >= allowed
    }
}
