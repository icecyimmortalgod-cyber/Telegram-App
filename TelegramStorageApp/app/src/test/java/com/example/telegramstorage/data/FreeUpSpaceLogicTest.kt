package com.example.telegramstorage.data

import org.junit.Assert.assertEquals
import org.junit.Test

class FreeUpSpaceLogicTest {

    private data class Media(val name: String, val size: Long)

    @Test
    fun onlyNonEmptyFilesNamedLikeAnUploadAreChecked() {
        val local = listOf(Media("IMG_1.jpg", 10), Media("IMG_2.jpg", 20), Media("IMG_1.jpg", 0), Media("VID_9.mp4", 30))
        val picked = FreeUpSpaceLogic.candidates(local, setOf("IMG_1.jpg", "VID_9.mp4"), { it.name }, { it.size })
        assertEquals(listOf(Media("IMG_1.jpg", 10), Media("VID_9.mp4", 30)), picked)
    }

    @Test
    fun nothingIsCheckedWhenNothingWasUploaded() {
        val picked = FreeUpSpaceLogic.candidates(listOf(Media("a.jpg", 1)), emptySet(), { it.name }, { it.size })
        assertEquals(emptyList<Media>(), picked)
    }

    @Test
    fun onlyFilesConfirmedOnTelegramAreOfferedForRemoval() {
        val byHash = mapOf(
            "aaa" to listOf(Media("IMG_1.jpg", 10)),
            "bbb" to listOf(Media("IMG_2.jpg", 20)),
            "ccc" to listOf(Media("copy1.jpg", 5), Media("copy2.jpg", 5)),
        )
        val safe = FreeUpSpaceLogic.safeItems(byHash, setOf("aaa", "ccc"))
        assertEquals(setOf("IMG_1.jpg", "copy1.jpg", "copy2.jpg"), safe.map { it.name }.toSet())
    }

    @Test
    fun aDeletedTelegramCopyMeansNothingIsOffered() {
        val safe = FreeUpSpaceLogic.safeItems(mapOf("aaa" to listOf(Media("IMG_1.jpg", 10))), emptySet())
        assertEquals(emptyList<Media>(), safe)
    }
}
