package com.example.telegramstorage.upload

import com.example.telegramstorage.api.TD_ERROR_WIFI_LOST
import com.example.telegramstorage.api.TdError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class UploadRetryPolicyTest {
    @Test
    fun connectionAndPartProblemsAreRetried() {
        assertTrue(UploadRetryPolicy.isTransient(TdError(400, "FILE_PARTS_INVALID")))
        assertTrue(UploadRetryPolicy.isTransient(TdError(400, "FILE_PART_3_MISSING")))
        assertTrue(UploadRetryPolicy.isTransient(TdError(502, "Bad Gateway")))
        assertTrue(UploadRetryPolicy.isTransient(TdError(500, "Internal")))
        assertTrue(UploadRetryPolicy.isTransient(TdError(-1, "Connection closed")))
        assertTrue(UploadRetryPolicy.isTransient(TdError(-1, "Request timed out")))
    }

    @Test
    fun problemsWithTheFileOrDeviceAreNotRetried() {
        assertFalse(UploadRetryPolicy.isTransient(TdError(400, "PHOTO_INVALID_DIMENSIONS")))
        assertFalse(UploadRetryPolicy.isTransient(TdError(-3, "too large")))
        assertFalse(UploadRetryPolicy.isTransient(TdError(-4, "no space")))
        assertFalse(UploadRetryPolicy.isTransient(TdError(-1, "Cannot open the selected file")))
        assertFalse(UploadRetryPolicy.isTransient(IOException("disk full")))
    }

    @Test
    fun floodWaitAndLostWifiAreLeftToTheWorkerBackoff() {
        assertFalse(UploadRetryPolicy.isTransient(TdError(429, "Too Many Requests: retry after 30")))
        assertFalse(UploadRetryPolicy.isTransient(TdError(TD_ERROR_WIFI_LOST, "Wi-Fi was lost")))
        assertFalse(UploadRetryPolicy.isTransient(TdError(com.example.telegramstorage.api.TD_ERROR_CHARGING_LOST, "Unplugged")))
    }

    @Test
    fun backoffGrows() {
        assertEquals(2_000L, UploadRetryPolicy.backoffMs(1))
        assertEquals(6_000L, UploadRetryPolicy.backoffMs(2))
        val jittered1 = UploadRetryPolicy.backoffWithJitterMs(1)
        assertTrue(jittered1 in 1_600L..2_400L)
    }
}
