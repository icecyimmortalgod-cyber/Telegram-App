package com.example.telegramstorage.upload

/**
 * Idempotency for "do this once": the same [key] is let through once per [windowMs]; an immediate repeat
 * (a double tap, a share sheet that fires twice, a retried request) is refused.
 * This app takes no payments, so the thing a double tap could do twice is queue the same upload twice.
 * Pure logic with an injected clock so it is unit tested on the JVM.
 */
class IdempotencyGuard(private val windowMs: Long, private val maxKeys: Int = 64) {
    private val seen = LinkedHashMap<String, Long>()

    /** True when [key] may go ahead; false when the same key already went ahead less than [windowMs] ago. */
    @Synchronized
    fun tryAcquire(key: String, nowMs: Long): Boolean {
        val it = seen.entries.iterator()
        while (it.hasNext()) if (nowMs - it.next().value >= windowMs) it.remove()
        if (seen.containsKey(key)) return false
        if (seen.size >= maxKeys) seen.remove(seen.keys.first())
        seen[key] = nowMs
        return true
    }
}
