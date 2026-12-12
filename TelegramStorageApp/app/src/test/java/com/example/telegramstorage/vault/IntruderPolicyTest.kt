package com.example.telegramstorage.vault

import com.example.telegramstorage.vault.intruder.IntruderPolicy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IntruderPolicyTest {

    @Test
    fun nothingIsCapturedWhileTheFeatureIsOff() {
        assertFalse(IntruderPolicy.shouldCapture(enabled = false, lastCaptureMs = 0L, nowMs = 1_000_000L))
    }

    @Test
    fun theFirstWrongPassphraseIsCapturedWhenOn() {
        assertTrue(IntruderPolicy.shouldCapture(enabled = true, lastCaptureMs = 0L, nowMs = 1_000_000L))
    }

    @Test
    fun photosAreSpacedAtLeastFiveSecondsApart() {
        val last = 1_000_000L
        assertFalse(IntruderPolicy.shouldCapture(true, last, last + 4_999L))
        assertTrue(IntruderPolicy.shouldCapture(true, last, last + 5_000L))
    }

    @Test
    fun aClockMovedBackDoesNotBlockCapture() {
        assertTrue(IntruderPolicy.shouldCapture(true, 2_000_000L, 1_000_000L))
    }

    @Test
    fun fileNamesRoundTripAndForeignNamesAreIgnored() {
        assertEquals(1234L, IntruderPolicy.timeOf(IntruderPolicy.fileName(1234L)))
        assertNull(IntruderPolicy.timeOf("notes.txt"))
        assertNull(IntruderPolicy.timeOf("intruder_abc.bin"))
        assertNull(IntruderPolicy.timeOf("intruder_5.bin.tmp"))
    }

    @Test
    fun onlyTheNewestTenPhotosAreKept() {
        val names = (1L..13L).map { IntruderPolicy.fileName(it) } + "other.dat"
        val prune = IntruderPolicy.toPrune(names)
        assertEquals(listOf(IntruderPolicy.fileName(3), IntruderPolicy.fileName(2), IntruderPolicy.fileName(1)), prune)
        assertFalse(prune.contains("other.dat"))
    }

    @Test
    fun packedFilesSplitBackIntoIvAndData() {
        val iv = ByteArray(12) { it.toByte() }
        val data = byteArrayOf(9, 8, 7)
        val (gotIv, gotData) = IntruderPolicy.unpack(IntruderPolicy.pack(iv, data))!!
        assertArrayEquals(iv, gotIv)
        assertArrayEquals(data, gotData)
    }

    @Test
    fun truncatedFilesAreRejected() {
        assertNull(IntruderPolicy.unpack(ByteArray(0)))
        assertNull(IntruderPolicy.unpack(byteArrayOf(12, 1, 2, 3)))
        assertNull(IntruderPolicy.unpack(byteArrayOf(0, 1, 2)))
    }
}
