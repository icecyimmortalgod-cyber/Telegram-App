package com.example.telegramstorage.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class TelegramStreamTest {

    private val file = ByteArray(10_000) { (it % 251).toByte() }
    private val asked = mutableListOf<Pair<Long, Int>>()
    private var closedId = -1

    private fun stream(fetch: suspend (Int, Long, Int) -> ByteArray = { _, pos, len ->
        asked += pos to len
        file.copyOfRange(pos.toInt(), (pos + len).toInt().coerceAtMost(file.size))
    }) = TelegramStream(7, file.size.toLong(), fetch) { closedId = it }

    @Test
    fun readsTheRequestedRangeOnly() {
        val buf = ByteArray(100)
        val n = stream().read(5_000, buf, 0, 100)
        assertEquals(100, n)
        assertArrayEquals(file.copyOfRange(5_000, 5_100), buf)
        assertEquals(listOf(5_000L to 100), asked)
    }

    @Test
    fun neverAsksPastTheEndAndSignalsEndOfFile() {
        val buf = ByteArray(500)
        assertEquals(40, stream().read(9_960, buf, 0, 500))
        assertEquals(listOf(9_960L to 40), asked)
        assertEquals(-1, stream().read(10_000, buf, 0, 500))
    }

    @Test
    fun seekingJumpsStraightToThatPart() {
        val s = stream()
        val buf = ByteArray(10)
        s.read(0, buf, 0, 10)
        s.read(8_000, buf, 0, 10)
        assertEquals(listOf(0L to 10, 8_000L to 10), asked)
    }

    @Test
    fun repeatedEmptyAnswersBecomeAnError() {
        val s = stream { _, _, _ -> ByteArray(0) }
        try {
            s.read(0, ByteArray(10), 0, 10)
            fail("expected IOException")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("no data"))
        }
    }

    @Test
    fun closingStopsTheDownloadOnceAndBlocksFurtherReads() {
        val s = stream()
        s.close()
        s.close()
        assertEquals(7, closedId)
        try {
            s.read(0, ByteArray(1), 0, 1)
            fail("expected IOException")
        } catch (_: IOException) {
        }
    }

    @Test
    fun rangeMath() {
        assertEquals(0, TelegramStreamMath.wanted(-1, 10, 100))
        assertEquals(0, TelegramStreamMath.wanted(100, 10, 100))
        assertEquals(5, TelegramStreamMath.wanted(95, 10, 100))
        assertEquals(10, TelegramStreamMath.wanted(0, 10, 100))
    }
}
