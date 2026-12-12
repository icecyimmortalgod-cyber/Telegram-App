package com.example.telegramstorage.share

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafeShareLogicTest {

    private fun entry(id: String, created: Long, expires: Long, name: String = "a.jpg") = SafeShareEntry(id, name, created, expires)

    @Test
    fun expiryIsComputedAndCheckedExactly() {
        assertEquals(1_000L + 600_000L, SafeShareLogic.expiresAt(1_000L, 10))
        assertFalse(SafeShareLogic.isExpired(5_000L, 4_999L))
        assertTrue(SafeShareLogic.isExpired(5_000L, 5_000L))
    }

    @Test
    fun offeredDurationsAreTenMinutesOneHourOneDay() {
        assertEquals(listOf(10L, 60L, 1440L), SafeShareLogic.DURATIONS_MINUTES.toList())
    }

    @Test
    fun fileNamesCannotEscapeTheirFolder() {
        assertEquals("passwd", SafeShareLogic.safeFileName("../../etc/passwd"))
        assertEquals("evil.txt", SafeShareLogic.safeFileName("C:\\temp\\evil.txt"))
        assertEquals("hidden", SafeShareLogic.safeFileName("...hidden"))
        assertEquals("file", SafeShareLogic.safeFileName("   "))
        assertEquals("file", SafeShareLogic.safeFileName("../"))
        assertEquals("ab.pdf", SafeShareLogic.safeFileName("a\u0000b\n.pdf"))
    }

    @Test
    fun veryLongNamesAreCutButKeepTheirExtension() {
        val name = "x".repeat(300) + ".jpg"
        val safe = SafeShareLogic.safeFileName(name)
        assertEquals(120, safe.length)
        assertTrue(safe.endsWith(".jpg"))
    }

    @Test
    fun onlyJpegPhotosHaveDetailsRemoved() {
        assertTrue(SafeShareLogic.canStripDetails("IMG_1.JPG"))
        assertTrue(SafeShareLogic.canStripDetails("a.jpeg"))
        assertFalse(SafeShareLogic.canStripDetails("a.png"))
        assertFalse(SafeShareLogic.canStripDetails("noextension"))
    }

    @Test
    fun expiredSharesAndTheOldestBeyondTheLimitAreStopped() {
        val now = 10_000L
        val expired = entry("e1", 1, 9_000)
        val live = (1..21).map { entry("l$it", it.toLong(), 50_000L) }
        val stop = SafeShareLogic.toStop(listOf(expired) + live, now)
        assertTrue(stop.contains(expired))
        assertTrue(stop.contains(live.first())) // the oldest live one is over the limit of 20
        assertEquals(2, stop.size)
    }

    @Test
    fun nextExpiryIsTheEarliestOrNull() {
        assertNull(SafeShareLogic.nextExpiry(emptyList()))
        assertEquals(5L, SafeShareLogic.nextExpiry(listOf(entry("a", 1, 9), entry("b", 1, 5))))
    }

    @Test
    fun entriesSurviveEncodingAndBrokenLinesAreIgnored() {
        val entries = listOf(entry("ab12", 1, 2, "my file.pdf"), entry("cd34", 3, 4, "tab\tname.jpg"))
        val back = SafeShareLogic.decode(SafeShareLogic.encode(entries))
        assertEquals(listOf("my file.pdf", "tab name.jpg"), back.map { it.name })
        assertEquals(2, SafeShareLogic.decode("garbage\n" + SafeShareLogic.encode(entries) + "\n\tx\ty\tz").size)
        assertEquals(0, SafeShareLogic.decode("../x\t1\t2\tn").size)
    }
}
