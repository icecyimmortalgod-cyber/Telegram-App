package com.example.telegramstorage.ui

import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap

/**
 * Prevents accidental double-taps from dispatching duplicate uploads, deletes, moves,
 * or unlock operations within a short idempotency window.
 */
object IdempotencyGuard {

    private val activeKeys = ConcurrentHashMap<String, Long>()

    /**
     * Executes [block] only if [key] is not currently within [windowMs] of a prior invocation.
     * Returns `true` if executed, `false` if deduplicated.
     * [block] may be omitted to use the result as a plain guard check.
     */
    fun runOnce(key: String, windowMs: Long = 500L, block: () -> Unit = {}): Boolean {
        val now = SystemClock.elapsedRealtime()
        val prev = activeKeys[key]
        if (prev != null && now - prev < windowMs) {
            return false
        }
        activeKeys[key] = now
        if (activeKeys.size > 64) {
            val cutoff = now - 5_000L
            activeKeys.entries.removeIf { it.value < cutoff }
        }
        block()
        return true
    }

    /** Clears [key] explicitly once an async operation finishes early. */
    fun release(key: String) {
        activeKeys.remove(key)
    }
}
