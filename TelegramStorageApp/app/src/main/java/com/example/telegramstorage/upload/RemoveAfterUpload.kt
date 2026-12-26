package com.example.telegramstorage.upload

import android.app.PendingIntent
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.net.toUri

/**
 * Optional "remove from phone after upload" for private uploads.
 *
 * Flow: the upload screen [arm]s the picked files, the worker calls [onUploaded] only after Telegram
 * confirmed the private send, and the next time a screen is shown the user is asked once; the system
 * itself then asks for the final OK (MediaStore delete request). Nothing is deleted without both.
 *
 * Supported on Android 11+ (API 30) for files that live in the media store. Anything else (older
 * Android, files from other document providers) is simply left on the phone. The sets hold URIs only,
 * in app-private preferences, and nothing here logs a URI or a name.
 */
object RemoveAfterUpload {
    private const val PREFS = "remove_after_upload"
    private const val KEY_ARMED = "armed"
    private const val KEY_READY = "ready"
    private const val MEDIA_DOCUMENTS = "com.android.providers.media.documents"

    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun set(ctx: Context, key: String): MutableSet<String> =
        prefs(ctx).getStringSet(key, emptySet()).orEmpty().toMutableSet()

    @Synchronized
    private fun update(ctx: Context, key: String, change: (MutableSet<String>) -> Unit) {
        val current = set(ctx, key)
        change(current)
        prefs(ctx).edit().putStringSet(key, current).apply()
    }

    /** Files the user asked to remove once uploaded. Called when a private upload starts with the box ticked. */
    fun arm(ctx: Context, uris: Collection<Uri>) {
        if (!isSupported()) return
        update(ctx, KEY_ARMED) { set -> uris.forEach { set.add(it.toString()) } }
    }

    /** A private upload started without the box ticked: a stale "armed" entry for the same file must not apply. */
    fun disarm(ctx: Context, uris: Collection<Uri>) {
        update(ctx, KEY_ARMED) { set -> uris.forEach { set.remove(it.toString()) } }
    }

    /** The private send of [uri] was confirmed by Telegram. If it was armed it becomes ready to remove. */
    fun onUploaded(ctx: Context, uri: String) {
        if (uri !in set(ctx, KEY_ARMED)) return
        update(ctx, KEY_ARMED) { it.remove(uri) }
        update(ctx, KEY_READY) { it.add(uri) }
    }

    /** Media-store URIs of everything waiting for the user's decision (documents that are not media files are dropped). */
    fun readyMediaUris(ctx: Context): List<Uri> {
        val all = set(ctx, KEY_READY)
        val media = all.mapNotNull { toMediaUri(it.toUri()) }.distinct()
        if (media.size != all.size) {
            // Entries that can never be removed (not in the media store) are forgotten, not kept forever.
            update(ctx, KEY_READY) { it.retainAll { s -> toMediaUri(s.toUri()) != null } }
        }
        return media
    }

    fun clearReady(ctx: Context) = update(ctx, KEY_READY) { it.clear() }

    /** The system confirmation for deleting [uris]. Null below Android 11. */
    fun deleteRequest(ctx: Context, uris: List<Uri>): IntentSender? {
        // The SDK check is written out here (not via isSupported) so lint can see it guards the API 30 call.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || uris.isEmpty()) return null
        val pending: PendingIntent = MediaStore.createDeleteRequest(ctx.contentResolver, uris)
        return pending.intentSender
    }

    /**
     * Maps a picked document URI such as content://com.android.providers.media.documents/document/video:42
     * to its media-store URI. A URI that already is a media-store one is returned as is.
     */
    internal fun toMediaUri(uri: Uri): Uri? {
        if (uri.authority == MediaStore.AUTHORITY) return uri
        if (uri.authority != MEDIA_DOCUMENTS) return null
        val docId = uri.lastPathSegment ?: return null
        val kind = docId.substringBefore(':', "")
        val id = docId.substringAfter(':', "").toLongOrNull() ?: return null
        val base = when (kind) {
            "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            "image" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            else -> return null
        }
        return android.content.ContentUris.withAppendedId(base, id)
    }
}
