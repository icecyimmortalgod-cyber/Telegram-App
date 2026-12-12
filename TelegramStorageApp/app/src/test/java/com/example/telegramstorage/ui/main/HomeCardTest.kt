package com.example.telegramstorage.ui.main

import com.example.telegramstorage.data.DustSummary
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeCardTest {

    private val mb = 1024L * 1024
    private val gb = 1024 * mb

    /** 9 dusty files, 1.2 GB, of 4 GB: a large share. */
    private val cluttered = DustSummary(dustFiles = 9, dustBytes = (1.2 * gb).toLong(), totalBytes = 4 * gb)

    private fun inputs(
        failed: Int = 0,
        active: Int = 0,
        canUpload: Boolean = true,
        dust: DustSummary = DustSummary.NONE,
        nudge: Boolean = true,
        celebration: Celebration? = null,
    ) = HomeCardInputs(failed, active, canUpload, dust, nudge, celebration)

    private fun resolve(i: HomeCardInputs) = HomeCardPolicy.resolve(i, dustMonths = 12)

    @Test
    fun nothingToDoIsHappy() {
        assertEquals(HomeCardState.Happy, resolve(inputs()))
    }

    @Test
    fun failedUploadsWorryTheBuddyEvenWhenEverythingElseApplies() {
        val all = inputs(failed = 2, active = 3, canUpload = false, dust = cluttered, celebration = Celebration.Freed(1))
        assertEquals(HomeCardState.Worried(2), resolve(all))
    }

    @Test
    fun uploadingIsBusyWhenAllowedAndSleepyWhenWifiOnlyHoldsItBack() {
        assertEquals(HomeCardState.Busy(3), resolve(inputs(active = 3, canUpload = true)))
        assertEquals(HomeCardState.Sleepy, resolve(inputs(active = 3, canUpload = false)))
    }

    @Test
    fun noWifiWithNothingQueuedIsNotSleepy() {
        assertEquals(HomeCardState.Happy, resolve(inputs(active = 0, canUpload = false)))
    }

    @Test
    fun busyAndSleepyOutrankDustAndCelebration() {
        val c = Celebration.Uploaded(1)
        assertEquals(HomeCardState.Busy(1), resolve(inputs(active = 1, dust = cluttered, celebration = c)))
        assertEquals(HomeCardState.Sleepy, resolve(inputs(active = 1, canUpload = false, dust = cluttered, celebration = c)))
    }

    @Test
    fun clutteredCarriesTheNumbersAndTheChosenTime() {
        val s = HomeCardPolicy.resolve(inputs(dust = cluttered), dustMonths = 24)
        assertEquals(HomeCardState.Cluttered(9, cluttered.dustBytes, 24), s)
    }

    @Test
    fun clutteredOutranksCelebratingButOnlyWhenTheNudgeIsAllowed() {
        val c = Celebration.Freed(210 * mb)
        assertTrue(resolve(inputs(dust = cluttered, celebration = c)) is HomeCardState.Cluttered)
        assertEquals(HomeCardState.Celebrating(c), resolve(inputs(dust = cluttered, nudge = false, celebration = c)))
    }

    @Test
    fun celebratingShowsItsReasonThenFallsBackToHappy() {
        val c = Celebration.Uploaded(4)
        assertEquals(HomeCardState.Celebrating(c), resolve(inputs(celebration = c)))
        assertEquals(HomeCardState.Happy, resolve(inputs(celebration = null)))
    }

    @Test
    fun dustIsALargeShareOnlyWhenBigEnoughInBytesAndInPercent() {
        assertTrue(HomeCardPolicy.isCluttered(cluttered))
        // 25 % exactly counts.
        assertTrue(HomeCardPolicy.isCluttered(DustSummary(5, 400 * mb, 1600 * mb)))
        // Just under 25 %.
        assertFalse(HomeCardPolicy.isCluttered(DustSummary(5, 400 * mb, 1600 * mb + 8)))
        // A big share of a tiny library is not worth a nudge.
        assertFalse(HomeCardPolicy.isCluttered(DustSummary(3, 50 * mb, 60 * mb)))
        // Lots of dust, but a small share of a huge library.
        assertFalse(HomeCardPolicy.isCluttered(DustSummary(100, 2 * gb, 40 * gb)))
        assertFalse(HomeCardPolicy.isCluttered(DustSummary.NONE))
    }

    @Test
    fun nudgeIsOfferedOncePerCalendarDay() {
        val today = 20_000L
        // First time ever, and the first time on a new day.
        assertTrue(DustNudgePolicy.mayShow(today, DustNudgePolicy.NEVER, showingNow = false))
        assertTrue(DustNudgePolicy.mayShow(today, today - 1, showingNow = false))
        // Already offered today and gone (dismissed, or Review tapped, or a later app start).
        assertFalse(DustNudgePolicy.mayShow(today, today, showingNow = false))
        // On screen right now: it stays (rotation, coming back to the app) until dismissed.
        assertTrue(DustNudgePolicy.mayShow(today, today, showingNow = true))
    }

    @Test
    fun epochDayFollowsTheLocalMidnight() {
        val tz = TimeZone.getTimeZone("Asia/Kolkata") // UTC+05:30
        val day = 20_000L
        val localMidnightUtc = day * 86_400_000L - 5.5 * 3_600_000
        assertEquals(day, DustNudgePolicy.epochDay(localMidnightUtc.toLong(), tz))
        assertEquals(day - 1, DustNudgePolicy.epochDay(localMidnightUtc.toLong() - 1, tz))
        assertEquals(day, DustNudgePolicy.epochDay(localMidnightUtc.toLong() + 86_400_000L - 1, tz))
    }
}
