package com.example.telegramstorage.upload

import com.example.telegramstorage.api.TD_ERROR_CHARGING_LOST
import com.example.telegramstorage.api.TD_ERROR_WIFI_LOST
import com.example.telegramstorage.api.TdError
import java.util.concurrent.ThreadLocalRandom

/**
 * Which upload failures are worth an automatic retry. Telegram answers some failures that are
 * the connection's fault, not the file's (a dropped connection, a part that went missing, a 5xx).
 * Everything else (file too big, no disk space, unreadable file, a 400 that is the file's fault)
 * would fail again, so it is marked failed right away.
 *
 * Flood-waits, "Wi-Fi lost", and "charging lost" are handled separately by the worker (it re-queues
 * and lets WorkManager back off), so they are not "transient" here.
 */
internal object UploadRetryPolicy {
    /** Total tries per file in one worker run (the first try plus two retries). */
    const val MAX_ATTEMPTS = 3

    fun isTransient(error: Throwable): Boolean {
        if (error !is TdError) return false
        if (error.code == TD_ERROR_WIFI_LOST || error.code == TD_ERROR_CHARGING_LOST) return false
        if (error.isFloodWait || error.retryAfterSeconds != null) return false
        if (error.code in 500..599) return true
        val m = error.errorMessage.lowercase()
        return m.contains("file_part") || // FILE_PARTS_INVALID, FILE_PART_x_MISSING
            m.contains("timeout") || m.contains("timed out") ||
            m.contains("connection") || m.contains("network")
    }

    /** Base wait before try number [attempt] + 1: 2 s, then 6 s. */
    fun backoffMs(attempt: Int): Long = if (attempt <= 1) 2_000L else 6_000L

    /** Wait with +/-20% jitter to avoid thundering-herd retries across parallel lanes. */
    fun backoffWithJitterMs(attempt: Int): Long {
        val base = backoffMs(attempt)
        val factor = ThreadLocalRandom.current().nextDouble(0.8, 1.2)
        return (base * factor).toLong().coerceAtLeast(500L)
    }
}
