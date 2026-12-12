package com.example.telegramstorage.ui.calendar

import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.TelegramFile
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarLogicTest {

    private val utc = ZoneId.of("UTC")

    private fun file(id: Long, category: FileCategory, at: LocalDate, hour: Int = 12) = TelegramFile(
        id = id, fileName = "f$id", fileSize = 1L, mimeType = "x/y", category = category, channelId = 1L, messageId = id,
        uploadedAt = Date(at.atTime(hour, 0).atZone(utc).toInstant().toEpochMilli()),
    )

    @Test
    fun novemberOf2025FillsFiveWeeksStartingOnTheMondayBeforeTheFirst() {
        val weeks = CalendarLogic.weeks(YearMonth.of(2025, 11))
        assertEquals(5, weeks.size)
        assertTrue(weeks.all { it.size == 7 })
        assertEquals(LocalDate.of(2025, 10, 27), weeks[0][0].date) // the faded 27..31 of the design
        assertFalse(weeks[0][0].inMonth)
        assertEquals(LocalDate.of(2025, 11, 1), weeks[0][5].date) // a Saturday
        assertTrue(weeks[0][5].inMonth)
        assertEquals(LocalDate.of(2025, 11, 30), weeks[4][6].date) // ends exactly on the Sunday
        assertTrue(weeks[4][6].inMonth)
    }

    @Test
    fun aMonthStartingOnSundayNeedsSixWeeks() {
        val weeks = CalendarLogic.weeks(YearMonth.of(2026, 11)) // 1 Nov 2026 is a Sunday
        assertEquals(6, weeks.size)
        assertEquals(LocalDate.of(2026, 10, 26), weeks[0][0].date)
        assertEquals(LocalDate.of(2026, 11, 1), weeks[0][6].date)
    }

    @Test
    fun aFebruaryStartingOnMondayIsExactlyFourWeeks() {
        val weeks = CalendarLogic.weeks(YearMonth.of(2027, 2))
        assertEquals(4, weeks.size)
        assertTrue(weeks.flatten().all { it.inMonth })
    }

    @Test
    fun everyDayOfTheMonthAppearsOnceAndInOrder() {
        val month = YearMonth.of(2024, 2) // leap year
        val inMonth = CalendarLogic.weeks(month).flatten().filter { it.inMonth }.map { it.date.dayOfMonth }
        assertEquals((1..29).toList(), inMonth)
    }

    @Test
    fun filesAreCountedPerLocalDay() {
        val d1 = LocalDate.of(2025, 11, 12)
        val times = listOf(
            d1.atTime(0, 0).atZone(utc).toInstant().toEpochMilli(),
            d1.atTime(23, 59).atZone(utc).toInstant().toEpochMilli(),
            d1.plusDays(1).atTime(0, 0).atZone(utc).toInstant().toEpochMilli(),
        )
        val counts = CalendarLogic.countByDay(times, utc)
        assertEquals(2, counts[d1])
        assertEquals(1, counts[d1.plusDays(1)])
        assertNull(counts[d1.minusDays(1)])
    }

    @Test
    fun dayStartsAreExactlyOneDayApart() {
        val d = LocalDate.of(2025, 11, 12)
        assertEquals(86_400_000L, CalendarLogic.startMillis(d.plusDays(1), utc) - CalendarLogic.startMillis(d, utc))
    }

    @Test
    fun defaultDayPrefersTodayThenNewestDayWithFilesThenTodayInTheCurrentMonth() {
        val month = YearMonth.of(2025, 11)
        val today = LocalDate.of(2025, 11, 20)
        val days = setOf(LocalDate.of(2025, 11, 5), LocalDate.of(2025, 11, 12), LocalDate.of(2025, 11, 20))
        assertEquals(today, CalendarLogic.defaultDay(month, today, days))
        assertEquals(LocalDate.of(2025, 11, 12), CalendarLogic.defaultDay(month, today, days - today))
        assertEquals(today, CalendarLogic.defaultDay(month, today, emptySet()))
    }

    @Test
    fun otherMonthsOpenOnTheirNewestDayOrNothing() {
        val today = LocalDate.of(2025, 11, 20)
        val month = YearMonth.of(2025, 9)
        assertEquals(LocalDate.of(2025, 9, 18), CalendarLogic.defaultDay(month, today, setOf(LocalDate.of(2025, 9, 3), LocalDate.of(2025, 9, 18))))
        assertNull(CalendarLogic.defaultDay(month, today, emptySet()))
        // days of other months in the set are ignored
        assertNull(CalendarLogic.defaultDay(month, today, setOf(LocalDate.of(2025, 10, 1))))
    }

    @Test
    fun filterOptionsListAllFirstThenOnlyCategoriesThatHaveFiles() {
        val day = LocalDate.of(2025, 11, 12)
        val files = listOf(
            file(1, FileCategory.IMAGES, day), file(2, FileCategory.IMAGES, day),
            file(3, FileCategory.VIDEOS, day), file(4, FileCategory.PDFS, day),
        )
        val options = CalendarLogic.filterOptions(files)
        assertEquals(listOf(null, FileCategory.IMAGES, FileCategory.VIDEOS, FileCategory.PDFS), options.map { it.category })
        assertEquals(listOf(4, 2, 1, 1), options.map { it.count })
    }

    @Test
    fun anEmptyDayStillHasTheAllChip() {
        assertEquals(listOf(DayFilterOption(null, 0)), CalendarLogic.filterOptions(emptyList()))
    }

    @Test
    fun applyFilterKeepsOnlyThatCategoryOrEverythingForNull() {
        val day = LocalDate.of(2025, 11, 12)
        val files = listOf(file(1, FileCategory.IMAGES, day), file(2, FileCategory.PDFS, day))
        assertEquals(listOf(2L), CalendarLogic.applyFilter(files, FileCategory.PDFS).map { it.id })
        assertEquals(2, CalendarLogic.applyFilter(files, null).size)
    }

    @Test
    fun arrangePutsMediaFirstThenOthersNewestFirst() {
        val day = LocalDate.of(2025, 11, 12)
        val files = listOf(
            file(1, FileCategory.PDFS, day, hour = 18),
            file(2, FileCategory.IMAGES, day, hour = 8),
            file(3, FileCategory.VIDEOS, day, hour = 9),
            file(4, FileCategory.DOCUMENTS, day, hour = 20),
            file(5, FileCategory.IMAGES, day, hour = 8), // same time as #2: higher id first
        )
        assertEquals(listOf(3L, 5L, 2L, 4L, 1L), CalendarLogic.arrange(files).map { it.id })
    }
}
