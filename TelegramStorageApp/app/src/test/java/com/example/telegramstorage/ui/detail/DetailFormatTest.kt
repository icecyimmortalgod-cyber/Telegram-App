package com.example.telegramstorage.ui.detail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailFormatTest {

    @Test
    fun longHashShowsFirstAndLastFour() {
        val hash = "9f3a" + "0".repeat(56) + "c71e"
        assertEquals("9f3a...c71e", DetailFormat.shortHash(hash))
    }

    @Test
    fun shortHashIsShownWhole() {
        assertEquals("abc123", DetailFormat.shortHash("abc123"))
        assertEquals("", DetailFormat.shortHash(""))
    }

    @Test
    fun extensionIsUpperCasedAndOnlyForPlainExtensions() {
        assertEquals("JPG", DetailFormat.extension("IMG_20251112_1843.jpg"))
        assertEquals("PDF", DetailFormat.extension("Invoice_Nov.pdf"))
        assertEquals("GZ", DetailFormat.extension("backup.tar.gz"))
        assertNull(DetailFormat.extension("README"))
        assertNull(DetailFormat.extension("trailing."))
        assertNull(DetailFormat.extension("odd.not a ext"))
        assertNull(DetailFormat.extension("long.extension"))
    }

    @Test
    fun sizeRulerIsLogarithmicBetweenOneKbAndOneGb() {
        assertEquals(0f, DetailFormat.sizeRuler(0L), 0f)
        assertEquals(0f, DetailFormat.sizeRuler(1024L), 0f)
        assertEquals(0.5f, DetailFormat.sizeRuler(1024L * 1000L), 0.001f) // 1000 KB, three decades of six
        assertEquals(1f, DetailFormat.sizeRuler(1024L * 1_000_000L), 0.001f)
        assertEquals(1f, DetailFormat.sizeRuler(Long.MAX_VALUE), 0f)
        val photo = DetailFormat.sizeRuler(4_200_000L)
        assertTrue(photo > 0.5f && photo < 0.7f)
    }

    @Test
    fun pixelsRulerScalesToFortyEightMegapixels() {
        assertEquals(0f, DetailFormat.pixelsRuler(0, 100), 0f)
        assertEquals(0.254f, DetailFormat.pixelsRuler(4032, 3024), 0.001f) // 12.2 MP of 48
        assertEquals(1f, DetailFormat.pixelsRuler(20000, 20000), 0f)
    }
}
