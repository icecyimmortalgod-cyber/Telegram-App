package com.example.telegramstorage.vault.keys

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoLockPolicyTest {

    @Test fun defaultIsFiveMinutesAndOneOfTheChoices() {
        assertEquals(300, AutoLockPolicy.DEFAULT_TIMEOUT_S)
        assertTrue(AutoLockPolicy.DEFAULT_TIMEOUT_S in AutoLockPolicy.TIMEOUTS_SECONDS)
        assertEquals(listOf(0, 30, 60, 300), AutoLockPolicy.TIMEOUTS_SECONDS.toList())
    }

    @Test fun unknownTimeoutFallsBackToDefault() {
        assertEquals(30, AutoLockPolicy.normalizeTimeout(30))
        assertEquals(300, AutoLockPolicy.normalizeTimeout(45))
        assertEquals(300, AutoLockPolicy.normalizeTimeout(-1))
    }

    @Test fun rightAwayLocksOnAnyLeave() {
        assertTrue(AutoLockPolicy.shouldLock(0, 0, false))
        assertTrue(AutoLockPolicy.shouldLock(500, 0, false))
    }

    @Test fun waitsForTheChosenTime() {
        assertFalse(AutoLockPolicy.shouldLock(59_999, 60, false))
        assertTrue(AutoLockPolicy.shouldLock(60_000, 60, false))
        assertFalse(AutoLockPolicy.shouldLock(29_999, 30, false))
        assertTrue(AutoLockPolicy.shouldLock(300_000, 300, false))
    }

    @Test fun pickerRoundTripDoesNotLockEvenRightAway() {
        assertFalse(AutoLockPolicy.shouldLock(60_000, 0, true))
        assertFalse(AutoLockPolicy.shouldLock(AutoLockPolicy.EXTERNAL_GRACE_MS - 1, 30, true))
        assertTrue(AutoLockPolicy.shouldLock(AutoLockPolicy.EXTERNAL_GRACE_MS, 0, true))
    }

    @Test fun graceNeverShortensALongTimeout() {
        assertFalse(AutoLockPolicy.shouldLock(200_000, 300, true))
        assertTrue(AutoLockPolicy.shouldLock(300_000, 300, true))
        assertEquals(300_000L, AutoLockPolicy.limitMs(300, true))
        assertEquals(AutoLockPolicy.EXTERNAL_GRACE_MS, AutoLockPolicy.limitMs(0, true))
        assertEquals(0L, AutoLockPolicy.limitMs(0, false))
    }

    @Test fun externalMarkOnlyCountsRightBeforeLeaving() {
        assertFalse(AutoLockPolicy.leftForExternalScreen(leftAt = 1_000, markAt = null))
        assertTrue(AutoLockPolicy.leftForExternalScreen(leftAt = 5_000, markAt = 1_000))
        assertTrue(AutoLockPolicy.leftForExternalScreen(leftAt = 0, markAt = 0)) // a mark at time 0 is a mark
        assertFalse(AutoLockPolicy.leftForExternalScreen(leftAt = 20_000, markAt = 1_000))
        assertFalse(AutoLockPolicy.leftForExternalScreen(leftAt = 500, markAt = 1_000))
    }

    // ---- AutoLockTracker (the same decisions, as the activities come and go) ----

    private var now = 0L
    private fun tracker() = AutoLockTracker { now }

    @Test fun firstStartNeverLocks() {
        assertFalse(tracker().onActivityStarted(0))
    }

    @Test fun backgroundShorterThanTheTimeoutDoesNotLock() {
        val t = tracker()
        t.onActivityStarted(60)
        now = 1_000
        assertEquals(60_000L, t.onActivityStopped(false, 60))
        now = 1_000 + 59_999
        assertFalse(t.onActivityStarted(60))
    }

    @Test fun backgroundAsLongAsTheTimeoutLocksOnReturn() {
        val t = tracker()
        t.onActivityStarted(60)
        now = 1_000
        t.onActivityStopped(false, 60)
        now = 1_000 + 60_000
        assertTrue(t.onActivityStarted(60))
    }

    @Test fun rotationIsNotLeavingTheApp() {
        val t = tracker()
        t.onActivityStarted(0)
        now = 100
        assertNull(t.onActivityStopped(changingConfigurations = true, timeoutSeconds = 0))
        now = 200
        assertFalse(t.onActivityStarted(0))
    }

    @Test fun anotherActivityStillStartedMeansNotInTheBackground() {
        val t = tracker()
        t.onActivityStarted(0)
        t.onActivityStarted(0)
        assertNull(t.onActivityStopped(false, 0))
        assertEquals(0L, t.onActivityStopped(false, 0))
    }

    @Test fun rightAwayStopsWithAZeroDelayAndLocksOnReturn() {
        val t = tracker()
        t.onActivityStarted(0)
        now = 50
        assertEquals(0L, t.onActivityStopped(false, 0))
        assertTrue(t.onActivityStarted(0))
    }

    @Test fun pickerRoundTripKeepsTheVaultOpenEvenRightAway() {
        val t = tracker()
        t.onActivityStarted(0)
        now = 1_000
        t.expectReturn()
        now = 2_000
        assertEquals(AutoLockPolicy.EXTERNAL_GRACE_MS, t.onActivityStopped(false, 0))
        now = 2_000 + 100_000
        assertFalse(t.onActivityStarted(0))
    }

    @Test fun anOldMarkDoesNotGiveGrace() {
        val t = tracker()
        t.onActivityStarted(30)
        now = 0
        t.expectReturn()
        now = 30_000
        assertEquals(30_000L, t.onActivityStopped(false, 30))
    }

    @Test fun afterAReturnTheNextLeaveSchedulesAgain() {
        val t = tracker()
        t.onActivityStarted(60)
        now = 1_000
        t.onActivityStopped(false, 60)
        now = 2_000
        assertFalse(t.onActivityStarted(60))
        now = 10_000
        assertEquals(60_000L, t.onActivityStopped(false, 60))
        now = 10_000 + 60_000
        assertTrue(t.onActivityStarted(60))
    }
}
