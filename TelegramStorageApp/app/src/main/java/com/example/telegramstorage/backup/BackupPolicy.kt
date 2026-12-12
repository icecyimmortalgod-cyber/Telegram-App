package com.example.telegramstorage.backup

import com.example.telegramstorage.api.TD_ERROR_CHARGING_LOST
import com.example.telegramstorage.api.TD_ERROR_WIFI_LOST
import com.example.telegramstorage.api.TdError
import java.io.IOException

/** What the backup loop should do after one file failed to upload. */
internal sealed interface FailureDecision {
    /** Wi-Fi, charging, or connectivity was lost mid-upload: not the file's fault. Stop quietly; the next run continues. */
    data object WifiLost : FailureDecision

    /** Telegram asked us to slow down: stay quiet until [backoffUntilMillis]. Does not count as an attempt. */
    data class RateLimited(val waitSeconds: Int, val backoffUntilMillis: Long) : FailureDecision

    /** Failed, but fewer than [BackupPolicy.MAX_ATTEMPTS] times: remember [attempts] and retry on a later run. */
    data class Retry(val attempts: Int) : FailureDecision

    /** Failed [attempts] times in a row: move it to the failed list and carry on with the next file. */
    data class GiveUp(val attempts: Int) : FailureDecision
}

/** The pure decision rules of auto backup (no Android, no prefs), so they can be unit-tested. */
internal object BackupPolicy {
    const val MAX_ATTEMPTS = 3
    const val DEFAULT_RETRY_AFTER_SECONDS = 60
    const val MIN_BACKOFF_SECONDS = 5
    const val MAX_BACKOFF_SECONDS = 6 * 3600

    fun isBackedOff(nowMillis: Long, backoffUntilMillis: Long): Boolean = nowMillis < backoffUntilMillis

    /**
     * Classify [error] for the file with id [itemId].
     * [previousFailId] / [previousFailCount] are the persisted "which file failed, how many times in a row" pair.
     */
    fun decide(
        error: Exception,
        itemId: Long,
        previousFailId: Long,
        previousFailCount: Int,
        nowMillis: Long,
    ): FailureDecision {
        if (isConnectivityOrPolicyPause(error)) return FailureDecision.WifiLost
        if (error is TdError && (error.isFloodWait || error.retryAfterSeconds != null)) {
            val wait = (error.retryAfterSeconds ?: DEFAULT_RETRY_AFTER_SECONDS)
                .coerceIn(MIN_BACKOFF_SECONDS, MAX_BACKOFF_SECONDS)
            return FailureDecision.RateLimited(wait, nowMillis + wait * 1000L)
        }
        val attempts = if (previousFailId == itemId) previousFailCount + 1 else 1
        return if (attempts < MAX_ATTEMPTS) FailureDecision.Retry(attempts) else FailureDecision.GiveUp(attempts)
    }

    /**
     * True for connectivity / timeout / charging / Wi-Fi interruptions that are not the file's
     * fault and must pause the run without burning the file's retry budget (P7-05).
     */
    private fun isConnectivityOrPolicyPause(error: Exception): Boolean {
        if (error is TdError) {
            if (error.code == TD_ERROR_WIFI_LOST || error.code == TD_ERROR_CHARGING_LOST) return true
            if (error.code in setOf(0, 408, 502, 503, 504)) return true
            val msg = error.errorMessage.lowercase()
            if (msg.contains("timeout") || msg.contains("network") || msg.contains("offline") ||
                msg.contains("connection") || msg.contains("unreachable")
            ) {
                return true
            }
        }
        if (error is IOException) {
            val msg = error.message.orEmpty().lowercase()
            if (error is java.net.SocketTimeoutException ||
                error is java.net.UnknownHostException ||
                error is java.net.ConnectException ||
                msg.contains("timeout") || msg.contains("network") || msg.contains("connection")
            ) {
                return true
            }
        }
        return false
    }

    /** Text shown next to a failed file in the app. */
    fun describe(error: Exception): String =
        (error as? TdError)?.errorMessage ?: error.message ?: error.javaClass.simpleName
}
