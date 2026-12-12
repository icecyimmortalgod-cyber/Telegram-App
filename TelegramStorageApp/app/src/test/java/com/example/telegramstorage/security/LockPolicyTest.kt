package com.example.telegramstorage.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LockPolicyTest {

    @Test fun rightAwayLocksOnAnyLeave() {
        assertTrue(LockPolicy.shouldLock(awayMs = 0, timeoutSeconds = 0, leftForExternalScreen = false))
        assertTrue(LockPolicy.shouldLock(awayMs = 500, timeoutSeconds = 0, leftForExternalScreen = false))
    }

    @Test fun waitsForTheChosenTime() {
        assertFalse(LockPolicy.shouldLock(29_999, 30, false))
        assertTrue(LockPolicy.shouldLock(30_000, 30, false))
        assertFalse(LockPolicy.shouldLock(59_999, 60, false))
        assertTrue(LockPolicy.shouldLock(300_000, 300, false))
    }

    @Test fun pickerRoundTripDoesNotLockEvenRightAway() {
        assertFalse(LockPolicy.shouldLock(60_000, 0, leftForExternalScreen = true))
        assertFalse(LockPolicy.shouldLock(LockPolicy.EXTERNAL_GRACE_MS - 1, 30, leftForExternalScreen = true))
        // ...but a long absence still locks.
        assertTrue(LockPolicy.shouldLock(LockPolicy.EXTERNAL_GRACE_MS, 0, leftForExternalScreen = true))
    }

    @Test fun graceNeverShortensALongTimeout() {
        assertFalse(LockPolicy.shouldLock(200_000, 300, leftForExternalScreen = true))
        assertTrue(LockPolicy.shouldLock(300_000, 300, leftForExternalScreen = true))
    }

    @Test fun externalMarkOnlyCountsRightBeforeLeaving() {
        assertFalse(LockPolicy.leftForExternalScreen(leftAt = 1_000, markAt = 0)) // never marked
        assertTrue(LockPolicy.leftForExternalScreen(leftAt = 5_000, markAt = 1_000))
        assertFalse(LockPolicy.leftForExternalScreen(leftAt = 20_000, markAt = 1_000)) // marked, but left much later
        assertFalse(LockPolicy.leftForExternalScreen(leftAt = 500, markAt = 1_000)) // mark is from after the leave
    }

    @Test fun timeoutChoices() {
        assertEquals(listOf(0, 30, 60, 300), LockPolicy.TIMEOUTS_SECONDS.toList())
        assertTrue(LockPolicy.DEFAULT_TIMEOUT_S in LockPolicy.TIMEOUTS_SECONDS)
    }
}
