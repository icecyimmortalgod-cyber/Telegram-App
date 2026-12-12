package com.example.telegramstorage.data

/**
 * Escapes [query] for `LIKE ... ESCAPE '\'`, so a search for "50%" or "a_b" matches those
 * characters literally instead of acting as wildcards.
 */
internal fun escapeLike(query: String): String =
    query.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
