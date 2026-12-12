package com.example.telegramstorage.share

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.InputStream
import java.security.SecureRandom

/** One file currently shared through "Safe share". */
data class SafeShareEntry(val id: String, val name: String, val createdAt: Long, val expiresAt: Long)

/** The pure rules of "Safe share", free of Android types so they can be unit tested. */
internal object SafeShareLogic {
    /** How long a shared copy stays available, in minutes (shown as 10 minutes / 1 hour / 24 hours). */
    val DURATIONS_MINUTES = longArrayOf(10L, 60L, 24L * 60L)

    /** The most shares kept at once; the oldest is stopped to make room. */
    const val MAX_ACTIVE = 20

    private val STRIPPABLE = setOf("jpg", "jpeg")

    fun expiresAt(nowMs: Long, minutes: Long): Long = nowMs + minutes * 60_000L

    fun isExpired(expiresAt: Long, nowMs: Long): Boolean = nowMs >= expiresAt

    /** A file name that cannot escape its folder: no path parts, no control characters, at most 120 characters. */
    fun safeFileName(name: String): String {
        val last = name.substringAfterLast('/').substringAfterLast('\\')
        val cleaned = last.filter { it >= ' ' && it != '\u007f' }.trim().trimStart('.')
        val limited = if (cleaned.length > 120) {
            val ext = cleaned.substringAfterLast('.', "").take(10)
            cleaned.take(120 - (if (ext.isEmpty()) 0 else ext.length + 1)) + (if (ext.isEmpty()) "" else ".$ext")
        } else {
            cleaned
        }
        return limited.ifEmpty { "file" }
    }

    /** Location and camera details can be removed from JPEG photos. */
    fun canStripDetails(fileName: String): Boolean = fileName.substringAfterLast('.', "").lowercase() in STRIPPABLE

    /** The entries to stop right now: everything expired, plus the oldest beyond [MAX_ACTIVE]. */
    fun toStop(entries: List<SafeShareEntry>, nowMs: Long): List<SafeShareEntry> {
        val expired = entries.filter { isExpired(it.expiresAt, nowMs) }
        val alive = entries - expired.toSet()
        val overflow = alive.sortedByDescending { it.createdAt }.drop(MAX_ACTIVE)
        return expired + overflow
    }

    /** The earliest expiry among [entries], or null when there are none. */
    fun nextExpiry(entries: List<SafeShareEntry>): Long? = entries.minOfOrNull { it.expiresAt }

    fun encode(entries: List<SafeShareEntry>): String =
        entries.joinToString("\n") { "${it.id}\t${it.createdAt}\t${it.expiresAt}\t${it.name.replace('\t', ' ').replace('\n', ' ')}" }

    fun decode(text: String): List<SafeShareEntry> = text.lines().mapNotNull { line ->
        val p = line.split('\t', limit = 4)
        if (p.size != 4) return@mapNotNull null
        val created = p[1].toLongOrNull() ?: return@mapNotNull null
        val expires = p[2].toLongOrNull() ?: return@mapNotNull null
        if (p[0].isEmpty() || !p[0].all { it.isLetterOrDigit() }) return@mapNotNull null
        SafeShareEntry(p[0], p[3], created, expires)
    }
}

/**
 * "Safe share": hands a file to another app as a temporary copy instead of a permanent one.
 *
 * The copy lives in this app's private cache, is opened through a one-off FileProvider link, stops
 * working at the chosen time (or the moment you press "Stop sharing"), and is then deleted.
 * JPEG photos can have their location and camera details removed first. Limit: once the other app has
 * opened the file it may have saved its own copy; stopping removes yours and the link, not theirs.
 */
class SafeShareManager(private val context: Context) {

    private val prefs = context.getSharedPreferences("safe_share_v1", Context.MODE_PRIVATE)
    private val root: File get() = File(context.cacheDir, "safe_share").also { it.mkdirs() }

    /** Copies [input] into a private temporary file and returns its entry and the link to hand out. */
    fun create(input: InputStream, displayName: String, minutes: Long, stripDetails: Boolean, nowMs: Long = System.currentTimeMillis()): Pair<SafeShareEntry, Uri> =
        synchronized(LOCK) {
            sweepLocked(nowMs)
            val name = SafeShareLogic.safeFileName(displayName)
            val id = randomId()
            val dir = File(root, id).also { it.mkdirs() }
            val file = File(dir, name)
            try {
                input.use { src -> file.outputStream().use { dst -> src.copyTo(dst) } }
                if (stripDetails && SafeShareLogic.canStripDetails(name)) stripDetails(file)
            } catch (e: Exception) {
                dir.deleteRecursively()
                throw e
            }
            val entry = SafeShareEntry(id, name, nowMs, SafeShareLogic.expiresAt(nowMs, minutes))
            save(load() + entry)
            entry to uriFor(entry)
        }

    fun uriFor(entry: SafeShareEntry): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", File(File(root, entry.id), entry.name))

    /** Shares that are still available, soonest to stop first. */
    fun active(nowMs: Long = System.currentTimeMillis()): List<SafeShareEntry> = synchronized(LOCK) {
        sweepLocked(nowMs)
        load().sortedBy { it.expiresAt }
    }

    /** Ends one share now: the link stops working and the copy is deleted. */
    fun stop(id: String) = synchronized(LOCK) {
        load().firstOrNull { it.id == id }?.let { stopLocked(it) }
        save(load().filterNot { it.id == id })
    }

    /** Ends every share that has expired; also removes stray copies nobody knows about. */
    fun sweep(nowMs: Long = System.currentTimeMillis()) = synchronized(LOCK) { sweepLocked(nowMs) }

    private fun sweepLocked(nowMs: Long) {
        val entries = load()
        val doomed = SafeShareLogic.toStop(entries, nowMs)
        doomed.forEach { stopLocked(it) }
        val kept = entries - doomed.toSet()
        if (doomed.isNotEmpty()) save(kept)
        val known = kept.map { it.id }.toSet()
        root.listFiles().orEmpty().filter { it.isDirectory && it.name !in known }.forEach { it.deleteRecursively() }
    }

    private fun stopLocked(entry: SafeShareEntry) {
        runCatching { context.revokeUriPermission(uriFor(entry), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        File(root, entry.id).deleteRecursively()
    }

    private fun load(): List<SafeShareEntry> = SafeShareLogic.decode(prefs.getString(KEY_ITEMS, "").orEmpty())

    private fun save(entries: List<SafeShareEntry>) {
        prefs.edit().putString(KEY_ITEMS, SafeShareLogic.encode(entries)).apply()
    }

    /** Removes location, camera make/model, time and owner details; keeps the picture and its rotation. */
    private fun stripDetails(file: File) {
        runCatching {
            val exif = ExifInterface(file.absolutePath)
            for (tag in STRIP_TAGS) exif.setAttribute(tag, null)
            exif.saveAttributes()
        }
    }

    /** The time the next share ends, or null when none are active (used to schedule the clean-up). */
    fun nextExpiry(): Long? = synchronized(LOCK) { SafeShareLogic.nextExpiry(load()) }

    private fun randomId(): String {
        val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val KEY_ITEMS = "items"
        val LOCK = Any()
        val STRIP_TAGS = listOf(
            ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
            ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
            ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
            ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_DATESTAMP,
            ExifInterface.TAG_GPS_PROCESSING_METHOD, ExifInterface.TAG_GPS_AREA_INFORMATION,
            ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_SOFTWARE,
            ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_ARTIST, ExifInterface.TAG_COPYRIGHT, ExifInterface.TAG_IMAGE_DESCRIPTION,
            ExifInterface.TAG_USER_COMMENT, ExifInterface.TAG_MAKER_NOTE, ExifInterface.TAG_CAMERA_OWNER_NAME,
            ExifInterface.TAG_BODY_SERIAL_NUMBER, ExifInterface.TAG_LENS_SERIAL_NUMBER,
        )
    }
}
