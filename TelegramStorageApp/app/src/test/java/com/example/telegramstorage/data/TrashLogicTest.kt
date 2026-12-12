package com.example.telegramstorage.data

import org.junit.Assert.assertEquals
import org.junit.Test

class TrashLogicTest {
    private val day = 24L * 60 * 60 * 1000

    @Test
    fun aFreshlyTrashedFileHasThirtyDaysLeft() {
        assertEquals(30, TrashLogic.daysLeft(expiresAtMs = 30 * day, nowMs = 0L))
    }

    @Test
    fun aPartlyUsedDayCountsAsAFullDay() {
        assertEquals(1, TrashLogic.daysLeft(expiresAtMs = 1_000L, nowMs = 0L))
        assertEquals(2, TrashLogic.daysLeft(expiresAtMs = day + 1, nowMs = 0L))
    }

    @Test
    fun expiredOrPastIsZero() {
        assertEquals(0, TrashLogic.daysLeft(expiresAtMs = 5_000L, nowMs = 5_000L))
        assertEquals(0, TrashLogic.daysLeft(expiresAtMs = 5_000L, nowMs = 9_000L))
    }
}
