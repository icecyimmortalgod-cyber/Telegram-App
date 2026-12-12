package com.example.telegramstorage.ui

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import com.example.telegramstorage.R
import com.example.telegramstorage.api.TdError

/**
 * A piece of user-facing text that a view model can emit without a Context.
 *
 * View models must not hold English literals (they could never be translated) and should not need
 * a Context either, so they emit a [UiText] and the Activity/Fragment turns it into a string with
 * [resolve] using the current configuration (language included).
 *
 * Arguments may be plain values (strings, numbers) or other [UiText] values, which are resolved
 * first. Use [Raw] only for text that is already final, such as an error message from Telegram.
 */
sealed class UiText {

    data class Res(@StringRes val id: Int, val args: List<Any> = emptyList()) : UiText()

    /** A quantity string; [count] picks the form and is also the first format argument. */
    data class Plural(@PluralsRes val id: Int, val count: Int, val args: List<Any> = listOf(count)) : UiText()

    data class Raw(val text: String) : UiText()

    fun resolve(context: Context): String = when (this) {
        is Res -> context.getString(id, *resolved(args, context))
        is Plural -> context.resources.getQuantityString(id, count, *resolved(args, context))
        is Raw -> text
    }

    companion object {
        fun of(@StringRes id: Int, vararg args: Any): UiText = Res(id, args.toList())

        fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): UiText =
            Plural(id, count, if (args.isEmpty()) listOf(count) else args.toList())

        private fun resolved(args: List<Any>, context: Context): Array<Any> =
            Array(args.size) { i -> (args[i] as? UiText)?.resolve(context) ?: args[i] }
    }
}

private const val MAX_DISPLAY_ERROR_CHARS = 200
private val FILE_PATH_PATTERN = Regex("""(?:/(?:data|storage|sdcard|mnt|cache|proc|sys|vendor|system|emulated|var|tmp|Users)/[^\s,:;)'"]+)""")

/** Strips local filesystem paths and caps overly long exception text before showing it in the UI. */
internal fun sanitizeErrorMessage(raw: String): String {
    val cleaned = FILE_PATH_PATTERN.replace(raw, "[file]")
        .replace(Regex("""\s+"""), " ")
        .trim()
    return if (cleaned.length <= MAX_DISPLAY_ERROR_CHARS) {
        cleaned
    } else {
        cleaned.take(MAX_DISPLAY_ERROR_CHARS - 1).trimEnd() + "\u2026"
    }
}

/** The text of an exception for display: Telegram's message for a [TdError], else the exception's own. */
internal fun Throwable.displayReason(): String =
    ((this as? TdError)?.errorMessage
        ?: message
        ?: javaClass.simpleName).let(::sanitizeErrorMessage)

/**
 * What to show the user for [this]: the translated text of an error the app raised itself
 * ([TdError.uiText]), else Telegram's or the exception's own message (sanitized and length-capped),
 * else a generic line.
 */
internal fun Throwable.displayText(): UiText {
    if (this is TdError) return uiText ?: UiText.Raw(sanitizeErrorMessage(errorMessage))
    val msg = message?.let(::sanitizeErrorMessage)?.takeIf { it.isNotEmpty() }
    return msg?.let { UiText.Raw(it) } ?: UiText.of(R.string.error_unknown)
}
