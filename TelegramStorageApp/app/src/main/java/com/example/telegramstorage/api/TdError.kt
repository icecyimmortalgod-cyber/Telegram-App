package com.example.telegramstorage.api

import com.example.telegramstorage.ui.UiText

/** [TdError.code] used by the app itself (not TDLib) when an upload is stopped because Wi-Fi was lost. */
const val TD_ERROR_WIFI_LOST = -2

/** [TdError.code] used by the app itself (not TDLib) when an upload is stopped because charging was lost. */
const val TD_ERROR_CHARGING_LOST = -5

/**
 * An error returned by TDLib, or raised by the app itself.
 *
 * [errorMessage] is plain English for logs and for the code that matches on it (retry policy).
 * When the app raises the error itself it also passes [uiText]: the same message as a string
 * resource, so the screen shows it in the user's language. Telegram's own messages have no
 * [uiText] and are shown as they are.
 */
data class TdError(
    val code: Int,
    val errorMessage: String,
    val uiText: UiText? = null,
) : Exception(errorMessage) {

    /** 429 = Telegram asked us to slow down (flood wait). */
    val isFloodWait: Boolean get() = code == 429

    /** Seconds to wait when [isFloodWait], parsed from "Too Many Requests: retry after N". */
    val retryAfterSeconds: Int?
        get() {
            val m = Regex("retry after (\\d+)").find(errorMessage)
            return m?.groupValues?.get(1)?.toIntOrNull()
        }

    override fun toString(): String = "TdError($code): $errorMessage"
}
