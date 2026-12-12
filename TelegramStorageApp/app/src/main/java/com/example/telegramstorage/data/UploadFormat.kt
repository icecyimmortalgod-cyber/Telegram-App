package com.example.telegramstorage.data

import android.content.Context

/**
 * "Send photos and videos as media" setting. ON by default.
 *
 * ON : images are sent as Telegram photos and videos as streamable videos, so they look like
 *      pictures and videos in Telegram. Telegram recompresses photos (videos keep their bytes).
 * OFF: everything is sent as an original, untouched file (shows as a file in Telegram).
 */
object UploadFormat {
    private const val PREFS = "upload_format"
    private const val KEY_AS_MEDIA = "as_media"
    private const val KEY_QUALITY_NOTE_SEEN = "quality_note_seen"

    fun asMedia(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AS_MEDIA, true)

    fun setAsMedia(ctx: Context, value: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_AS_MEDIA, value).apply()
    }

    /**
     * The upload screen explains once that Telegram recompresses photos sent as photos. True once
     * the user has acknowledged it (or gone to Settings from it); it is never shown again.
     */
    fun qualityNoteSeen(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_QUALITY_NOTE_SEEN, false)

    fun markQualityNoteSeen(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_QUALITY_NOTE_SEEN, true).apply()
    }

    /** Whether the one-time quality note should be on screen for [hasPhotos] in the selection. */
    fun shouldShowQualityNote(ctx: Context, hasPhotos: Boolean): Boolean =
        hasPhotos && asMedia(ctx) && !qualityNoteSeen(ctx)
}
