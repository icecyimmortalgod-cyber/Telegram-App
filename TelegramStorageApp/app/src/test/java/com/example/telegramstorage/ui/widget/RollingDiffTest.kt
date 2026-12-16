package com.example.telegramstorage.ui.widget

import com.example.telegramstorage.ui.widget.RollingDiff.Change
import com.example.telegramstorage.ui.widget.RollingDiff.Travel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RollingDiffTest {

    @Test
    fun onlyTheChangedDigitRolls() {
        val r = RollingDiff.diff("Uploading… 42%", "Uploading… 43%")!!
        assertEquals(listOf(Change(12, '2', '3')), r.changes)
        assertEquals(Travel.UP, r.travel)
    }

    @Test
    fun fallingNumbersRollDown() {
        val r = RollingDiff.diff("12 s", "11 s")!!
        assertEquals(listOf(Change(1, '2', '1')), r.changes)
        assertEquals(Travel.DOWN, r.travel)
    }

    @Test
    fun countdownForcesDownEvenWhenTheNumberRises() {
        assertEquals(Travel.DOWN, RollingDiff.diff("11 s", "12 s", countdown = true)!!.travel)
        assertEquals(Travel.UP, RollingDiff.diff("11 s", "12 s")!!.travel)
    }

    @Test
    fun aNewLeadingDigitRollsInFromNothing() {
        val r = RollingDiff.diff("9%", "10%")!!
        assertEquals(listOf(Change(0, null, '1'), Change(1, '9', '0')), r.changes)
        assertEquals(Travel.UP, r.travel)
    }

    @Test
    fun aDroppedLeadingDigitStillRollsTheRest() {
        val r = RollingDiff.diff("10 s", "9 s")!!
        assertEquals(listOf(Change(0, '0', '9')), r.changes)
        assertEquals(Travel.DOWN, r.travel)
    }

    @Test
    fun aChangedLabelSwitchesWithoutRolling() {
        assertNull(RollingDiff.diff("1 min", "59 s"))
        assertNull(RollingDiff.diff("Waiting for Wi-Fi", "42%"))
        assertNull(RollingDiff.diff("Uploading… 42%", "42%"))
    }

    @Test
    fun emptyOrUnchangedTextDoesNotRoll() {
        assertNull(RollingDiff.diff("", "42%"))
        assertNull(RollingDiff.diff("42%", ""))
        assertNull(RollingDiff.diff("42%", "42%"))
    }

    @Test
    fun firstNumberReadsTheFirstRunOfDigits() {
        assertEquals(5L, RollingDiff.firstNumber("5 h 20 min"))
        assertEquals(42L, RollingDiff.firstNumber("Uploading… 42%"))
        assertNull(RollingDiff.firstNumber("Waiting"))
        assertNull(RollingDiff.firstNumber("1234567890123456789012"))
    }
}
