package com.example.telegramstorage.release

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/** Small local-only labels for the Telegram library. No file bytes or credentials are stored here. */
@Singleton
class LibraryMetadataStore @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("library_metadata_v1", Context.MODE_PRIVATE)

    fun isFavorite(id: Long): Boolean = prefs.getBoolean("fav_$id", false)
    fun setFavorite(id: Long, value: Boolean) { prefs.edit().putBoolean("fav_$id", value).apply() }

    fun tags(id: Long): List<String> = readList("tags_$id")
    fun setTags(id: Long, tags: List<String>) = writeList("tags_$id", tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(20))

    fun album(id: Long): String? = prefs.getString("album_$id", null)
    fun setAlbum(id: Long, name: String?) { prefs.edit().apply { if (name.isNullOrBlank()) remove("album_$id") else putString("album_$id", name.trim().take(60)) }.apply() }

    fun markVerified(id: Long, at: Long = System.currentTimeMillis()) { prefs.edit().putLong("verified_$id", at).putLong("checked_$id", at).apply() }
    fun verifiedAt(id: Long): Long? = prefs.getLong("verified_$id", 0L).takeIf { it > 0L }
    fun markChecked(id: Long, at: Long = System.currentTimeMillis()) { prefs.edit().putLong("checked_$id", at).apply() }
    fun markUnverified(id: Long, at: Long = System.currentTimeMillis()) { prefs.edit().remove("verified_$id").putLong("checked_$id", at).apply() }
    fun checkedAt(id: Long): Long? = prefs.getLong("checked_$id", 0L).takeIf { it > 0L }

    fun clear(id: Long) {
        prefs.edit().remove("fav_$id").remove("tags_$id").remove("album_$id")
            .remove("verified_$id").remove("checked_$id").apply()
    }

    fun clearAll() {
        prefs.edit().clear().apply()
    }

    fun favorites(): Set<Long> = prefs.all.keys.filter { it.startsWith("fav_") && prefs.getBoolean(it, false) }
        .mapNotNull { it.removePrefix("fav_").toLongOrNull() }.toSet()

    private fun readList(key: String): List<String> = runCatching {
        val a = JSONArray(prefs.getString(key, "[]"))
        (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotBlank) }
    }.getOrDefault(emptyList())
    private fun writeList(key: String, values: List<String>) {
        val a = JSONArray().also { out -> values.forEach { out.put(it) } }
        prefs.edit().putString(key, a.toString()).apply()
    }
}
