package com.example.telegramstorage.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartCleanupLogicTest {

    private data class Media(val name: String, val added: Long)

    private fun media(name: String, added: Long) = Media(name, added)

    private fun extras(groups: List<List<Media>>) = SmartCleanupLogic.duplicateExtras(groups, { it.added }, { it.name })

    @Test
    fun screenshotsAreFoundByNameOrFolder() {
        assertTrue(SmartCleanupLogic.isScreenshot("Screenshot_20260101.png", "Pictures/", false))
        assertTrue(SmartCleanupLogic.isScreenshot("IMG_1.png", "Pictures/Screenshots/", false))
        assertFalse(SmartCleanupLogic.isScreenshot("IMG_1.jpg", "DCIM/Camera/", false))
    }

    @Test
    fun aVideoIsNeverCalledAScreenshot() {
        assertFalse(SmartCleanupLogic.isScreenshot("Screenshot_rec.mp4", "Movies/Screenshots/", true))
    }

    @Test
    fun bigVideosNeedTwoHundredMegabytesAndToBeVideos() {
        assertTrue(SmartCleanupLogic.isBigVideo(SmartCleanupLogic.BIG_VIDEO_BYTES, true))
        assertFalse(SmartCleanupLogic.isBigVideo(SmartCleanupLogic.BIG_VIDEO_BYTES - 1, true))
        assertFalse(SmartCleanupLogic.isBigVideo(SmartCleanupLogic.BIG_VIDEO_BYTES * 2, false))
    }

    @Test
    fun eachExtraComesWithTheCopyThatIsKept() {
        val original = media("IMG_1.jpg", added = 100)
        val copy = media("IMG_1 (1).jpg", added = 200)
        val another = media("IMG_1 copy.jpg", added = 300)
        val pairs = SmartCleanupLogic.duplicatePairs(listOf(listOf(another, copy, original)), { it.added }, { it.name })
        assertEquals(setOf(copy to original, another to original), pairs.toSet())
        assertEquals(2, pairs.size)
    }

    @Test
    fun theOldestCopyOfADuplicateIsKept() {
        val original = media("IMG_1.jpg", added = 100)
        val copy = media("IMG_1 (1).jpg", added = 200)
        val left = extras(listOf(listOf(copy, original)))
        assertEquals(listOf(copy), left)
    }

    @Test
    fun whenAddedTogetherTheShorterNameIsKeptAndTheChoiceIsStable() {
        val a = media("IMG_1.jpg", added = 100)
        val b = media("IMG_1_copy.jpg", added = 100)
        assertEquals(listOf(b), extras(listOf(listOf(a, b))))
        assertEquals(listOf(b), extras(listOf(listOf(b, a))))
    }

    @Test
    fun aFileWithNoTwinIsNeverAnExtra() {
        assertEquals(emptyList<Media>(), extras(listOf(listOf(media("only.jpg", 1)))))
    }

    @Test
    fun threeCopiesLeaveTwoExtras() {
        val group = listOf(media("a.jpg", 1), media("a1.jpg", 2), media("a22.jpg", 3))
        assertEquals(2, extras(listOf(group)).size)
    }

    @Test
    fun aFlatPictureIsBlurryAndAnEdgyOneIsNot() {
        val w = 16
        val h = 16
        val flat = IntArray(w * h) { 128 }
        val checker = IntArray(w * h) { i -> if (((i % w) + (i / w)) % 2 == 0) 0 else 255 }
        assertTrue(SmartCleanupLogic.isBlurry(SmartCleanupLogic.laplacianVariance(flat, w, h)))
        assertFalse(SmartCleanupLogic.isBlurry(SmartCleanupLogic.laplacianVariance(checker, w, h)))
    }

    @Test
    fun aTinyPictureIsNotSuggestedAsBlurry() {
        assertFalse(SmartCleanupLogic.isBlurry(SmartCleanupLogic.laplacianVariance(IntArray(4), 2, 2)))
    }
}
