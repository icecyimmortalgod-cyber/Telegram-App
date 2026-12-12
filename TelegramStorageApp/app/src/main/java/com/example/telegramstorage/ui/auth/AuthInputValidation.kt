package com.example.telegramstorage.ui.auth

/** Validation for credentials and Telegram login inputs. Does not transform passwords. */
internal object AuthInputValidation {
    fun apiId(value: String): Int? {
        val trimmed = value.trim()
        if (trimmed.isEmpty() || !trimmed.all { it in '0'..'9' }) return null
        return trimmed.toIntOrNull()?.takeIf { it > 0 }
    }

    fun apiHash(value: String): Boolean = value.trim().matches(Regex("^[0-9a-fA-F]{32}$"))

    /**
     * Validates an international phone number. Requires a leading `+` and 7 to 15 ASCII digits
     * after stripping spaces, hyphens, and parentheses.
     */
    fun phone(value: String): String? {
        val normalized = value.trim()
            .replace(" ", "")
            .replace("-", "")
            .replace("(", "")
            .replace(")", "")
        if (!normalized.startsWith("+")) return null
        val digits = normalized.substring(1)
        return normalized.takeIf { digits.length in 7..15 && digits.all { c -> c in '0'..'9' } }
    }

    fun code(value: String): Boolean = value.trim().matches(Regex("^[0-9]{4,10}$"))

    // Telegram's cloud password is not hashed by this client; it is sent to TDLib over TLS.
    // Preserve whitespace exactly rather than silently changing the user's password.
    fun password(value: String): Boolean = value.isNotEmpty() && value.length <= 1024
}
