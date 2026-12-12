package com.example.telegramstorage.data

/** The pure rules of the trash, kept free of Android types so they can be unit tested. */
internal object TrashLogic {
    private const val DAY_MS = 24L * 60 * 60 * 1000

    /** Whole days left before a trashed file is deleted for good; a partly used day counts as a full one; never below 0. */
    fun daysLeft(expiresAtMs: Long, nowMs: Long): Int {
        val left = expiresAtMs - nowMs
        if (left <= 0L) return 0
        return ((left + DAY_MS - 1) / DAY_MS).toInt()
    }
}
