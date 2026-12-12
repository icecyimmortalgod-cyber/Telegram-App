package com.example.telegramstorage.data

import android.content.Context

/** How one file in the library looks from Telegram right now. */
enum class HealthStatus {
    /** The message is there and holds a file that can be downloaded. */
    OK,

    /** The message was deleted from the channel: the file is gone from Telegram. */
    MISSING,

    /** The message is there but holds no downloadable file. */
    NO_FILE,

    /** The file in Telegram has a different size than the one saved when it was uploaded. */
    SIZE_CHANGED,

    /** Telegram could not be asked (offline, channel unreachable). Says nothing about the file itself. */
    UNCHECKED,
}

/** What kind of file the Telegram message holds (photos are recompressed by Telegram, so their size is not compared). */
enum class RemoteKind { DOCUMENT, VIDEO, PHOTO, OTHER }

data class HealthItem(val file: TelegramFile, val status: HealthStatus)

/** The result of one "Backup health" check. */
data class HealthReport(val checkedAtMillis: Long, val items: List<HealthItem>) {
    val total: Int get() = items.size
    val okCount: Int get() = items.count { it.status == HealthStatus.OK }
    val uncheckedCount: Int get() = items.count { it.status == HealthStatus.UNCHECKED }

    /** Files that really have a problem (not counting "could not ask Telegram"), worst first. */
    val problems: List<HealthItem>
        get() = items.filter { it.status != HealthStatus.OK && it.status != HealthStatus.UNCHECKED }
            .sortedWith(compareBy({ BackupHealthLogic.severity(it.status) }, { it.file.fileName.lowercase() }))

    val isHealthy: Boolean get() = problems.isEmpty() && uncheckedCount == 0 && total > 0
}

/** The pure decisions of the health check, kept free of Android and TDLib types so they can be unit tested. */
internal object BackupHealthLogic {

    /** [messageExists] false = Telegram has no such message any more. Sizes of photos are never compared. */
    fun classify(
        messageExists: Boolean,
        hasMainFile: Boolean,
        kind: RemoteKind,
        remoteSize: Long,
        recordedSize: Long,
    ): HealthStatus = when {
        !messageExists -> HealthStatus.MISSING
        !hasMainFile -> HealthStatus.NO_FILE
        (kind == RemoteKind.DOCUMENT || kind == RemoteKind.VIDEO) &&
            recordedSize > 0 && remoteSize > 0 && remoteSize != recordedSize -> HealthStatus.SIZE_CHANGED
        else -> HealthStatus.OK
    }

    /** Lower = worse, so the report lists lost files first. */
    fun severity(status: HealthStatus): Int = when (status) {
        HealthStatus.MISSING -> 0
        HealthStatus.NO_FILE -> 1
        HealthStatus.SIZE_CHANGED -> 2
        HealthStatus.UNCHECKED -> 3
        HealthStatus.OK -> 4
    }
}

/** The last health check's headline numbers, kept so the Storage screen can show them without re-checking. */
object BackupHealthPrefs {
    private const val PREFS = "backup_health_v1"

    data class Summary(val checkedAtMillis: Long, val total: Int, val problems: Int, val unchecked: Int)

    fun save(ctx: Context, report: HealthReport) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong("at", report.checkedAtMillis)
            .putInt("total", report.total)
            .putInt("problems", report.problems.size)
            .putInt("unchecked", report.uncheckedCount)
            .apply()
    }

    fun last(ctx: Context): Summary? {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val at = p.getLong("at", 0L)
        if (at <= 0L) return null
        return Summary(at, p.getInt("total", 0), p.getInt("problems", 0), p.getInt("unchecked", 0))
    }
}
