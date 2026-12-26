package com.example.telegramstorage.scan

import android.content.Context

/**
 * Videos from a private folder that are waiting for the user's choice (Private, Normal or Skip).
 * Only the count is ever shown. Held in app-private preferences; backup is disabled app-wide
 * (allowBackup=false), so this never leaves the phone. A waiting video is never uploaded anywhere.
 */
object ScanReviewStore {
    private const val PREFS = "private_review"
    private const val KEY_WAITING = "waiting"

    private val lock = Any()

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun count(ctx: Context): Int = synchronized(lock) { waiting(ctx).size }

    /** Adds [uris] to the waiting list; ones already waiting are kept once. */
    fun addAll(ctx: Context, uris: Collection<String>) {
        if (uris.isEmpty()) return
        synchronized(lock) {
            val merged = waiting(ctx) + uris
            prefs(ctx).edit().putStringSet(KEY_WAITING, merged).commit()
        }
    }

    /** Takes every waiting item off the list and returns it (the caller routes each one). */
    fun takeAll(ctx: Context): List<String> = synchronized(lock) {
        val all = waiting(ctx).toList()
        prefs(ctx).edit().remove(KEY_WAITING).commit()
        all
    }

    fun clear(ctx: Context) = synchronized(lock) { prefs(ctx).edit().clear().commit(); Unit }

    private fun waiting(ctx: Context): Set<String> = prefs(ctx).getStringSet(KEY_WAITING, emptySet()).orEmpty().toSet()
}
