package com.example.telegramstorage.upload

import com.example.telegramstorage.api.TdError
import java.io.IOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap

/**
 * Decides whether a failed upload should stay queued (the connection's fault) instead of being marked failed.
 *
 * - While uploads are not possible (offline, Wi-Fi gone, charger out) nothing is the file's fault.
 * - A connection error while online pauses the queue at most [MAX_PAUSES] times per file, so a file that
 *   always ends this way is eventually marked failed and cannot block the files behind it.
 */
internal class UploadPauseRule(private val isOnline: () -> Boolean) {
    private val pauses = ConcurrentHashMap<Long, Int>()

    fun shouldPause(itemId: Long, error: Exception): Boolean {
        if (!isOnline()) return true
        if (!isConnectionProblem(error)) return false
        if (pauses.merge(itemId, 1, Int::plus)!! <= MAX_PAUSES) return true
        pauses.remove(itemId) // marked failed now; a manual Retry starts with a fresh count
        return false
    }

    companion object {
        const val MAX_PAUSES = 3

        fun isConnectionProblem(error: Exception): Boolean = when (error) {
            is TdError -> UploadRetryPolicy.isTransient(error) || error.code == 408 ||
                error.errorMessage.lowercase().let { m ->
                    m.contains("request aborted") || m.contains("offline") || m.contains("unreachable")
                }
            is SocketTimeoutException, is UnknownHostException, is ConnectException, is SocketException -> true
            is IOException -> error.message.orEmpty().lowercase().let { m ->
                m.contains("timeout") || m.contains("network") || m.contains("connection")
            }
            else -> false
        }
    }
}
