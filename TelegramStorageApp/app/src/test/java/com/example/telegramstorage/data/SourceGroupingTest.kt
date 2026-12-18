package com.example.telegramstorage.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SourceGroupingTest {
    private fun s(tag: String?, cat: FileCategory, n: Int, bytes: Long) = SourceStat(tag, cat, n, bytes)

    @Test fun groupsByTagBiggestFirstAndUntaggedLast() {
        val out = SourceGrouping.summarize(
            listOf(
                s(null, FileCategory.IMAGES, 50, 9_000),
                s("Camera", FileCategory.IMAGES, 10, 100),
                s("Camera", FileCategory.VIDEOS, 2, 500),
                s("Snapchat", FileCategory.IMAGES, 5, 50),
            ),
        )
        assertEquals(listOf("Camera", "Snapchat", null), out.map { it.tag })
        assertEquals(12, out[0].files)
        assertEquals(600L, out[0].bytes)
        assertEquals(FileCategory.VIDEOS, out[0].topCategory)
    }

    @Test fun tagsDifferingByCaseAreOneGroup() {
        val out = SourceGrouping.summarize(listOf(s("Camera", FileCategory.IMAGES, 1, 10), s("camera", FileCategory.VIDEOS, 1, 20)))
        assertEquals(1, out.size)
        assertEquals(2, out[0].files)
    }

    @Test fun emptyGroupsAreDropped() {
        assertEquals(emptyList<SourceSummary>(), SourceGrouping.summarize(listOf(s("Camera", FileCategory.IMAGES, 0, 0))))
    }
}
