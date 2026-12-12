package com.example.telegramstorage.backup

import com.example.telegramstorage.api.TD_ERROR_WIFI_LOST
import com.example.telegramstorage.api.TdError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class BackupPolicyTest {
    private val now = 1_000_000L

    private fun decide(e: Exception, itemId: Long = 1, failId: Long = -1, failCount: Int = 0) =
        BackupPolicy.decide(e, itemId, failId, failCount, now)

    // ---- Wi-Fi loss ----

    @Test
    fun wifiLossIsNotTheFilesFault() {
        assertEquals(
            FailureDecision.WifiLost,
            decide(TdError(TD_ERROR_WIFI_LOST, "Upload stopped because Wi-Fi was lost."), failId = 1, failCount = 2),
        )
    }

    // ---- rate limiting ----

    @Test
    fun floodWaitPausesForTheRequestedTimeAndIsNotAnAttempt() {
        val d = decide(TdError(429, "Too Many Requests: retry after 30"))
        assertEquals(FailureDecision.RateLimited(30, now + 30_000L), d)
    }

    @Test
    fun floodWaitWithoutADelayWaitsAMinute() {
        assertEquals(FailureDecision.RateLimited(60, now + 60_000L), decide(TdError(429, "Too Many Requests")))
    }

    @Test
    fun anyErrorMentioningRetryAfterIsTreatedAsRateLimiting() {
        val d = decide(TdError(420, "FLOOD_WAIT: retry after 12"))
        assertEquals(FailureDecision.RateLimited(12, now + 12_000L), d)
    }

    @Test
    fun theWaitIsClampedToBetweenFiveSecondsAndSixHours() {
        assertEquals(5, (decide(TdError(429, "retry after 1")) as FailureDecision.RateLimited).waitSeconds)
        assertEquals(6 * 3600, (decide(TdError(429, "retry after 999999")) as FailureDecision.RateLimited).waitSeconds)
    }

    @Test
    fun rateLimitingNeverTouchesTheFailureCount() {
        // Even a file already on attempt 2 is not pushed to "give up" by a flood wait.
        val d = decide(TdError(429, "retry after 10"), itemId = 5, failId = 5, failCount = 2)
        assertTrue(d is FailureDecision.RateLimited)
    }

    // ---- failure counting ----

    @Test
    fun aNewFailingFileStartsAtOneAndIsRetried() {
        assertEquals(FailureDecision.Retry(1), decide(TdError(400, "boom"), itemId = 7))
    }

    @Test
    fun theSameFileFailingAgainCountsUpAndGivesUpAtTheLimit() {
        assertEquals(FailureDecision.Retry(2), decide(TdError(400, "boom"), itemId = 7, failId = 7, failCount = 1))
        assertEquals(FailureDecision.GiveUp(3), decide(TdError(400, "boom"), itemId = 7, failId = 7, failCount = 2))
        assertEquals(3, BackupPolicy.MAX_ATTEMPTS)
    }

    @Test
    fun aDifferentFileResetsTheCount() {
        assertEquals(FailureDecision.Retry(1), decide(TdError(400, "boom"), itemId = 8, failId = 7, failCount = 2))
    }

    @Test
    fun aStaleCountFromTheLimitOnwardsStillGivesUp() {
        // e.g. recordFailure threw after the count was saved: the next run must not loop forever.
        assertEquals(FailureDecision.GiveUp(4), decide(TdError(400, "boom"), itemId = 7, failId = 7, failCount = 3))
    }

    @Test
    fun nonTelegramErrorsCountLikeAnyOther() {
        assertEquals(FailureDecision.Retry(1), decide(IOException("disk full")))
        assertEquals(FailureDecision.GiveUp(3), decide(IllegalStateException("x"), itemId = 2, failId = 2, failCount = 2))
    }

    // ---- backoff window ----

    @Test
    fun backoffEndsExactlyAtTheDeadline() {
        assertTrue(BackupPolicy.isBackedOff(nowMillis = 99, backoffUntilMillis = 100))
        assertFalse(BackupPolicy.isBackedOff(nowMillis = 100, backoffUntilMillis = 100))
        assertFalse(BackupPolicy.isBackedOff(nowMillis = 5, backoffUntilMillis = 0))
    }

    // ---- text shown next to a failed file ----

    @Test
    fun describePrefersTelegramsTextThenTheMessageThenTheClassName() {
        assertEquals("FILE_PARTS_INVALID", BackupPolicy.describe(TdError(400, "FILE_PARTS_INVALID")))
        assertEquals("disk full", BackupPolicy.describe(IOException("disk full")))
        assertEquals("IllegalStateException", BackupPolicy.describe(IllegalStateException()))
    }
}
