package com.example.telegramstorage.release

import android.content.Context
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.FileStatus
import com.example.telegramstorage.data.TelegramFile
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Date
import javax.inject.Inject
import javax.inject.Singleton

data class RecycleBinItem(val file: TelegramFile, val trashedAt: Long) {
    val expiresAt: Long get() = trashedAt + RECYCLE_RETENTION_MS
    companion object { const val RECYCLE_RETENTION_MS = 30L * 24 * 60 * 60 * 1000 }
}

/** Thirty-day soft-delete index. The Telegram message is retained until the item expires or is purged. */
@Singleton
class RecycleBinStore @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("recycle_bin_v1", Context.MODE_PRIVATE)
    @Synchronized fun all(): List<RecycleBinItem> = decode(prefs.getString(KEY, "[]") ?: "[]")
        .sortedByDescending { it.trashedAt }
    @Synchronized fun put(file: TelegramFile) {
        val items = all().filterNot { it.file.id == file.id } + RecycleBinItem(file, System.currentTimeMillis())
        save(items)
    }
    @Synchronized fun remove(id: Long) = save(all().filterNot { it.file.id == id })
    @Synchronized fun clearAll() { prefs.edit().clear().apply() }
    @Synchronized fun expired(now: Long = System.currentTimeMillis()): List<RecycleBinItem> = all().filter { it.expiresAt <= now }
    private fun save(items: List<RecycleBinItem>) {
        val a = JSONArray()
        items.forEach { item ->
            val f = item.file
            a.put(JSONObject().put("trashed", item.trashedAt).put("id", f.id).put("name", f.fileName)
                .put("size", f.fileSize).put("mime", f.mimeType).put("category", f.category.name)
                .put("channel", f.channelId).put("message", f.messageId).put("fileId", f.fileId)
                .put("local", f.localPath).put("uploaded", f.uploadedAt.time).put("status", f.status.name)
                .put("thumb", f.thumbFileId).put("mini", f.miniThumb).put("taken", f.takenAt?.time ?: JSONObject.NULL)
                .put("hash", f.contentHash).put("opened", f.lastOpenedAt?.time ?: JSONObject.NULL).put("keep", f.keepForever))
        }
        prefs.edit().putString(KEY, a.toString()).apply()
    }
    private fun decode(raw: String): List<RecycleBinItem> = runCatching {
        val a = JSONArray(raw)
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val category = runCatching { FileCategory.valueOf(o.getString("category")) }.getOrNull() ?: return@mapNotNull null
            val status = runCatching { FileStatus.valueOf(o.optString("status", "UPLOADED")) }.getOrDefault(FileStatus.UPLOADED)
            val file = TelegramFile(
                id = o.optLong("id"), fileName = o.optString("name"), fileSize = o.optLong("size"),
                mimeType = o.optString("mime"), category = category, channelId = o.optLong("channel"),
                messageId = o.optLong("message"), fileId = o.optString("fileId").takeIf(String::isNotBlank),
                localPath = o.optString("local").takeIf(String::isNotBlank), uploadedAt = Date(o.optLong("uploaded")),
                status = status, thumbFileId = o.optString("thumb").takeIf(String::isNotBlank),
                miniThumb = o.optString("mini").takeIf(String::isNotBlank),
                takenAt = o.optLong("taken").takeIf { it > 0L }?.let(::Date),
                contentHash = o.optString("hash").takeIf(String::isNotBlank),
                lastOpenedAt = o.optLong("opened").takeIf { it > 0L }?.let(::Date), keepForever = o.optBoolean("keep"),
            )
            RecycleBinItem(file, o.optLong("trashed"))
        }
    }.getOrDefault(emptyList())
    private companion object { const val KEY = "items" }
}
