package com.example.telegramstorage.data

import android.content.Context

/** Files the user starred. Kept on this phone, keyed by where the file lives in Telegram. */
object Favourites {
    private const val PREFS = "favourites"
    private const val KEY = "items"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun key(file: TelegramFile) = "${file.channelId}:${file.messageId}"

    fun contains(context: Context, file: TelegramFile): Boolean =
        prefs(context).getStringSet(KEY, emptySet()).orEmpty().contains(key(file))

    /** Returns true if the file is a favourite after the change. */
    fun toggle(context: Context, file: TelegramFile): Boolean {
        val items = HashSet(prefs(context).getStringSet(KEY, emptySet()).orEmpty())
        val added = items.add(key(file))
        if (!added) items.remove(key(file))
        prefs(context).edit().putStringSet(KEY, items).apply()
        return added
    }

    fun clear(context: Context) {
        prefs(context).edit().clear().commit()
    }
}
