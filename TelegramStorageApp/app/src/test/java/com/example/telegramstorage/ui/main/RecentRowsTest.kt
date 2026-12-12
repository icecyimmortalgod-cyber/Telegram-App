package com.example.telegramstorage.ui.main

import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Test

class RecentRowsTest {

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int = 0) =
        Calendar.getInstance().apply { set(year, month, day, hour, minute, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis

    private val now = at(2026, Calendar.NOVEMBER, 27, 8, 50)

    @Test
    fun sameDayIsToday_evenLateAtNight() {
        assertEquals(0, dayOffset(at(2026, Calendar.NOVEMBER, 27, 0, 1), now))
        assertEquals(0, dayOffset(at(2026, Calendar.NOVEMBER, 27, 8, 0), now))
    }

    @Test
    fun theDayBeforeIsYesterday_evenIfLessThan24HoursAgo() {
        assertEquals(1, dayOffset(at(2026, Calendar.NOVEMBER, 26, 23, 59), now))
    }

    @Test
    fun olderDaysCountWholeCalendarDays() {
        assertEquals(7, dayOffset(at(2026, Calendar.NOVEMBER, 20, 12), now))
    }
}
