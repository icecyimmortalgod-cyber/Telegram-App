package com.example.telegramstorage.data

import android.content.Context
import java.util.Calendar
import java.util.Date

/**
 * "Dust": files you have not opened in this app for a long time. Opening a file in Telegram itself is not
 * visible to the app, and files that were already in the channel count from their upload date until opened here.
 * Dust only suggests; nothing is ever deleted without a confirmation.
 */
object DustPolicy {
    const val DEFAULT_MONTHS = 12
    val CHOICES_MONTHS = intArrayOf(6, 12, 24)

    private const val PREFS = "dust"
    private const val KEY_MONTHS = "months"
    private const val KEY_NUDGE_DAY = "nudge_day"

    fun months(ctx: Context): Int =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_MONTHS, DEFAULT_MONTHS)
            .takeIf { it in CHOICES_MONTHS } ?: DEFAULT_MONTHS

    fun setMonths(ctx: Context, months: Int) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_MONTHS, months).apply()
    }

    /** The calendar day (days since 1970, local) the home card last offered the dust nudge; -1 = never. */
    fun lastNudgeDay(ctx: Context): Long =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_NUDGE_DAY, -1L)

    fun setLastNudgeDay(ctx: Context, day: Long) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_NUDGE_DAY, day).apply()
    }

    /** Files whose reference date is before this moment are dusty. */
    fun cutoffMillis(nowMillis: Long, months: Int): Long =
        Calendar.getInstance().apply { timeInMillis = nowMillis; add(Calendar.MONTH, -months) }.timeInMillis

    fun isDusty(file: TelegramFile, cutoffMillis: Long): Boolean =
        !file.keepForever && file.dustReference.time < cutoffMillis

    /** Whole calendar months the file has been untouched (consistent with [cutoffMillis]). */
    fun ageMonths(reference: Date, nowMillis: Long): Int {
        if (nowMillis <= reference.time) return 0
        val start = Calendar.getInstance().apply { timeInMillis = reference.time }
        val end = Calendar.getInstance().apply { timeInMillis = nowMillis }
        var months = (end.get(Calendar.YEAR) - start.get(Calendar.YEAR)) * 12 +
            (end.get(Calendar.MONTH) - start.get(Calendar.MONTH))
        val probe = (start.clone() as Calendar).apply { add(Calendar.MONTH, months) }
        if (probe.timeInMillis > nowMillis) months--
        return months.coerceAtLeast(0)
    }

    /** Age chip text: "1y", "2y", "3y+"; null for files untouched for less than a year. */
    fun ageChip(ageMonths: Int): String? = when {
        ageMonths >= 36 -> "3y+"
        ageMonths >= 24 -> "2y"
        ageMonths >= 12 -> "1y"
        else -> null
    }

    /** Opacity of a file's preview: the longer it has been untouched, the more faded. Kept files never fade. */
    fun fadeAlpha(ageMonths: Int, keepForever: Boolean): Float = when {
        keepForever -> 1f
        ageMonths >= 36 -> 0.55f
        ageMonths >= 24 -> 0.62f
        ageMonths >= 12 -> 0.72f
        ageMonths >= 6 -> 0.85f
        else -> 1f
    }
}

/** What a category list shows: its search text, the Dusty filter, the sort. */
data class ListSpec(
    val category: FileCategory,
    val query: String = "",
    val dustyOnly: Boolean = false,
    /** Files with a reference date before this are dusty (always set, it also colours the timeline). */
    val dustCutoff: Long = 0L,
    val biggestFirst: Boolean = false,
    /** Only files with this source tag; [SourceTag.UNTAGGED] = files without one; null = any. */
    val sourceTag: String? = null,
)

/** One month on the timeline rail: how many files and how many of them are dusty. */
data class MonthBucket(val ym: String, val n: Int, val dusty: Int)

/** Builds the SQL of the category list and of the timeline months (pure, unit tested). */
internal object ListSql {
    private fun where(spec: ListSpec): Pair<String, List<Any>> {
        val sql = StringBuilder("category = ?")
        val args = ArrayList<Any>()
        args += spec.category.name
        val q = spec.query.trim()
        if (q.isNotEmpty()) {
            val escaped = escapeLike(q)
            // Matches the file name or the words found inside a photo.
            sql.append(" AND (file_name LIKE '%' || ? || '%' ESCAPE '\\' OR ocr_text LIKE '%' || ? || '%' ESCAPE '\\' OR source_tag LIKE '%' || ? || '%' ESCAPE '\\')")
            args += escaped
            args += escaped
            args += escaped
        }
        when (val tag = spec.sourceTag) {
            null -> Unit
            SourceTag.UNTAGGED -> sql.append(" AND source_tag IS NULL")
            else -> {
                sql.append(" AND source_tag = ? COLLATE NOCASE")
                args += tag
            }
        }
        if (spec.dustyOnly) {
            sql.append(" AND keep_forever = 0 AND COALESCE(last_opened_at, uploaded_at) < ?")
            args += spec.dustCutoff
        }
        return sql.toString() to args
    }

    fun list(spec: ListSpec): Pair<String, Array<Any>> {
        val (w, args) = where(spec)
        val order = if (spec.biggestFirst) "file_size DESC, id DESC" else "COALESCE(taken_at, uploaded_at) DESC, id DESC"
        return "SELECT * FROM telegram_files WHERE $w ORDER BY $order" to args.toTypedArray()
    }

    fun months(spec: ListSpec): Pair<String, Array<Any>> {
        val (w, args) = where(spec)
        val sql = "SELECT strftime('%Y-%m', COALESCE(taken_at, uploaded_at) / 1000, 'unixepoch', 'localtime') AS ym, " +
            "COUNT(*) AS n, " +
            "SUM(CASE WHEN keep_forever = 0 AND COALESCE(last_opened_at, uploaded_at) < ? THEN 1 ELSE 0 END) AS dusty " +
            "FROM telegram_files WHERE $w GROUP BY ym ORDER BY ym DESC"
        return sql to (listOf<Any>(spec.dustCutoff) + args).toTypedArray()
    }
}
