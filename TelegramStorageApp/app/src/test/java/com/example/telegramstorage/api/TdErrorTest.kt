package com.example.telegramstorage.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TdErrorTest {
    @Test
    fun code429IsFloodWait() {
        assertTrue(TdError(429, "Too Many Requests: retry after 7").isFloodWait)
        assertFalse(TdError(400, "Bad Request").isFloodWait)
    }

    @Test
    fun retryAfterIsParsedFromTheMessage() {
        assertEquals(7, TdError(429, "Too Many Requests: retry after 7").retryAfterSeconds)
        assertEquals(3600, TdError(420, "FLOOD_WAIT: retry after 3600").retryAfterSeconds)
    }

    @Test
    fun retryAfterIsNullWhenAbsentOrNotANumber() {
        assertNull(TdError(429, "Too Many Requests").retryAfterSeconds)
        assertNull(TdError(429, "retry after soon").retryAfterSeconds)
    }

    @Test
    fun messageAndToStringKeepTheTelegramText() {
        val e = TdError(400, "CHAT_ADMIN_REQUIRED")
        assertEquals("CHAT_ADMIN_REQUIRED", e.message)
        assertEquals("TdError(400): CHAT_ADMIN_REQUIRED", e.toString())
    }
}
