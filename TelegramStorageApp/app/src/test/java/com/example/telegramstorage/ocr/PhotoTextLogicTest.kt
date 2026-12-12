package com.example.telegramstorage.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoTextLogicTest {

    @Test
    fun smallPhotosAreNotShrunk() {
        assertEquals(1, PhotoTextLogic.sampleSize(1200, 800))
        assertEquals(1, PhotoTextLogic.sampleSize(PhotoTextLogic.MAX_SIDE, 100))
    }

    @Test
    fun bigPhotosAreShrunkByPowersOfTwoButStayReadable() {
        val sample = PhotoTextLogic.sampleSize(4000, 3000)
        assertEquals(1, sample) // 4000 / 2 = 2000 is already under the limit, so no shrink
        val bigSample = PhotoTextLogic.sampleSize(8000, 6000)
        assertEquals(2, bigSample)
        assertTrue(8000 / bigSample >= PhotoTextLogic.MAX_SIDE / 2)
    }

    @Test
    fun spacesAndLineBreaksCollapseToOneSpace() {
        assertEquals("Invoice No 42 Total 1,250", PhotoTextLogic.clean("  Invoice No 42\n\nTotal\t1,250  \n"))
    }

    @Test
    fun noWordsGivesEmptyText() {
        assertEquals("", PhotoTextLogic.clean(" \n \t"))
    }

    @Test
    fun veryLongTextIsCut() {
        val long = "word ".repeat(10_000)
        assertEquals(PhotoTextLogic.MAX_CHARS, PhotoTextLogic.clean(long).length)
    }
}
