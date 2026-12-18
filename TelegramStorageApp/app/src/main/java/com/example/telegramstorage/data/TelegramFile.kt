package com.example.telegramstorage.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.ColumnInfo
import androidx.room.Index
import com.example.telegramstorage.R
import java.util.Date

/** Category a file belongs to, matching one Telegram broadcast channel. */
enum class FileCategory {
    IMAGES, VIDEOS, PDFS, DOCUMENTS, OTHER;

    fun label(res: android.content.res.Resources): String = when (this) {
        IMAGES -> res.getString(R.string.category_images)
        VIDEOS -> res.getString(R.string.category_videos)
        PDFS -> res.getString(R.string.category_pdfs)
        DOCUMENTS -> res.getString(R.string.category_documents)
        OTHER -> res.getString(R.string.category_other)
    }

    companion object {
        fun fromMimeType(mime: String?): FileCategory {
            val m = (mime ?: "").lowercase()
            return when {
                m.startsWith("image/") -> IMAGES
                m.startsWith("video/") -> VIDEOS
                m == "application/pdf" -> PDFS
                m.startsWith("application/") || m.startsWith("text/") -> DOCUMENTS
                else -> OTHER
            }
        }

        fun fromExtension(fileName: String?): FileCategory {
            val name = (fileName ?: "").lowercase()
            return when {
                name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png") ||
                name.endsWith(".gif") || name.endsWith(".webp") || name.endsWith(".heic") ||
                name.endsWith(".bmp") -> IMAGES
                name.endsWith(".mp4") || name.endsWith(".mov") || name.endsWith(".avi") ||
                name.endsWith(".mkv") || name.endsWith(".webm") || name.endsWith(".3gp") -> VIDEOS
                name.endsWith(".pdf") -> PDFS
                name.endsWith(".doc") || name.endsWith(".docx") || name.endsWith(".xls") ||
                name.endsWith(".xlsx") || name.endsWith(".ppt") || name.endsWith(".pptx") ||
                name.endsWith(".txt") || name.endsWith(".rtf") || name.endsWith(".csv") ||
                name.endsWith(".md") || name.endsWith(".epub") -> DOCUMENTS
                else -> OTHER
            }
        }
    }
}

/** Status of an upload / download job. */
enum class FileStatus {
    QUEUED, UPLOADING, UPLOADED, FAILED, DOWNLOADING, DOWNLOADED
}

/** Local metadata for a file stored in Telegram. */
@Entity(
    tableName = "telegram_files",
    indices = [
        Index(value = ["content_hash"], unique = true),
        Index(value = ["channel_id", "message_id"], unique = true),
        Index(value = ["file_id"]),
    ],
)
data class TelegramFile(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    @ColumnInfo(name = "file_name")
    val fileName: String,

    @ColumnInfo(name = "file_size")
    val fileSize: Long,

    @ColumnInfo(name = "mime_type")
    val mimeType: String,

    @ColumnInfo(name = "category")
    val category: FileCategory,

    @ColumnInfo(name = "channel_id")
    val channelId: Long,

    @ColumnInfo(name = "message_id")
    val messageId: Long,

    /** Telegram remote file_id (for re-downloading via downloadFile). */
    @ColumnInfo(name = "file_id")
    val fileId: String? = null,

    @ColumnInfo(name = "local_path")
    val localPath: String? = null,

    @ColumnInfo(name = "uploaded_at")
    val uploadedAt: Date = Date(),

    @ColumnInfo(name = "status")
    val status: FileStatus = FileStatus.UPLOADED,

    /** Telegram remote id of the small preview image (null if the file has none). */
    @ColumnInfo(name = "thumb_file_id")
    val thumbFileId: String? = null,

    /** ~40 px inline preview (base64 JPEG), shown instantly while the real thumbnail loads. */
    @ColumnInfo(name = "mini_thumb")
    val miniThumb: String? = null,

    /** When the photo/video was taken (EXIF / gallery date). Null if unknown; then the upload date is used. */
    @ColumnInfo(name = "taken_at")
    val takenAt: Date? = null,

    /** SHA-256 (hex) of the original bytes that were uploaded. Null for rows imported from the channel. Unique. */
    @ColumnInfo(name = "content_hash")
    val contentHash: String? = null,

    /** When the file was last opened in this app (detail screen). Null = never; then the upload date counts. */
    @ColumnInfo(name = "last_opened_at")
    val lastOpenedAt: Date? = null,

    /** "Keep forever": the file is never flagged as dusty. */
    @ColumnInfo(name = "keep_forever", defaultValue = "0")
    val keepForever: Boolean = false,

    /**
     * Words found inside a photo by on-device text recognition (stored only in the encrypted local database).
     * Null = not scanned yet; empty = scanned, no text found.
     */
    @ColumnInfo(name = "ocr_text")
    val ocrText: String? = null,

    /** Where the file came from on the phone ("Camera", "Screenshots", "Snapchat"...). Null = unknown. Also in the Telegram caption. */
    @ColumnInfo(name = "source_tag")
    val sourceTag: String? = null,
) {
    /** The date dust is measured from: last opened in the app, else when it was uploaded. */
    val dustReference: Date get() = lastOpenedAt ?: uploadedAt

    /** Date the gallery sorts and groups by. */
    val displayDate: Date get() = takenAt ?: uploadedAt

    val isMedia: Boolean get() = category == FileCategory.IMAGES || category == FileCategory.VIDEOS
}
