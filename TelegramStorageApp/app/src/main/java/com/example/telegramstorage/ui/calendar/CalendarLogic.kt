package com.example.telegramstorage.ui.calendar

import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.TelegramFile
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** One cell of the month grid; [inMonth] is false for the days of the neighbouring months that fill the first and last week. */
data class CalendarCell(val date: LocalDate, val inMonth: Boolean)

/** One filter chip of a day: [category] null means "All". */
data class DayFilterOption(val category: FileCategory?, val count: Int)

/** The date maths and list rules of the Calendar screen, kept free of Android so they can be unit tested. */
object CalendarLogic {

    /** How much of a day's ring is filled: 26% per file type, as in the design; full from four types. */
    fun ringFraction(types: Int): Float = (types * 0.26f).coerceIn(0f, 1f)

    /** The weeks (Monday first) that cover [month]; as many rows as the month needs (4 to 6). */
    fun weeks(month: YearMonth): List<List<CalendarCell>> {
        val first = month.atDay(1)
        val lead = first.dayOfWeek.value - 1 // Monday = 1, so Monday leads by 0
        val start = first.minusDays(lead.toLong())
        val weekCount = (lead + month.lengthOfMonth() + 6) / 7
        return (0 until weekCount).map { week ->
            (0 until 7).map { day ->
                val date = start.plusDays((week * 7 + day).toLong())
                CalendarCell(date, YearMonth.from(date) == month)
            }
        }
    }

    /** Start of [date] in [zone] as epoch millis (inclusive end of the day before). */
    fun startMillis(date: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Long =
        date.atStartOfDay(zone).toInstant().toEpochMilli()

    /** Number of files per local day for the given file dates. */
    fun countByDay(times: List<Long>, zone: ZoneId = ZoneId.systemDefault()): Map<LocalDate, Int> =
        times.groupingBy { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }.eachCount()

    /** Number of different file types per local day. */
    fun typesByDay(files: List<TelegramFile>, zone: ZoneId = ZoneId.systemDefault()): Map<LocalDate, Int> =
        files.groupBy { Instant.ofEpochMilli(it.displayDate.time).atZone(zone).toLocalDate() }
            .mapValues { (_, day) -> day.distinctBy { it.category }.size }

    /**
     * The day to show when a month opens: today when it has files, else the newest day with files, else today
     * (only in the current month, so "nothing today" is visible), else none.
     */
    fun defaultDay(month: YearMonth, today: LocalDate, daysWithFiles: Set<LocalDate>): LocalDate? {
        val inMonth = daysWithFiles.filter { YearMonth.from(it) == month }
        val isCurrentMonth = YearMonth.from(today) == month
        return when {
            isCurrentMonth && today in inMonth -> today
            inMonth.isNotEmpty() -> inMonth.max()
            isCurrentMonth -> today
            else -> null
        }
    }

    /** "All" first, then one option per category that has files that day (in the usual category order). */
    fun filterOptions(files: List<TelegramFile>): List<DayFilterOption> =
        listOf(DayFilterOption(null, files.size)) +
            FileCategory.values().mapNotNull { category ->
                files.count { it.category == category }.takeIf { it > 0 }?.let { DayFilterOption(category, it) }
            }

    /** [files] of [category], or all of them when [category] is null. */
    fun applyFilter(files: List<TelegramFile>, category: FileCategory?): List<TelegramFile> =
        if (category == null) files else files.filter { it.category == category }

    /** The order inside the day card: photos and videos first, then everything else; newest first in each group. */
    fun arrange(files: List<TelegramFile>): List<TelegramFile> =
        files.sortedWith(compareBy<TelegramFile>({ !it.isMedia }, { -it.displayDate.time }, { -it.id }))
}
