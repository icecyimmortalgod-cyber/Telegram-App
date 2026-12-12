package com.example.telegramstorage.ui.main

import com.example.telegramstorage.data.CategoryUsage
import com.example.telegramstorage.data.DustSummary
import com.example.telegramstorage.data.FileCategory
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeStateTest {

    @Test
    fun gaugeIsDustBytesOverTotalBytes() {
        assertEquals(0.25f, HomeState.gaugeFraction(250L, 1000L), 0.0001f)
        assertEquals(1f, HomeState.gaugeFraction(1000L, 1000L), 0.0001f)
        assertEquals(0f, HomeState.gaugeFraction(0L, 1000L), 0.0001f)
    }

    @Test
    fun gaugeIsZeroWhenNothingIsStored() {
        assertEquals(0f, HomeState.gaugeFraction(0L, 0L), 0f)
        assertEquals(0f, HomeState.gaugeFraction(500L, 0L), 0f) // never divide by zero
    }

    @Test
    fun gaugeNeverLeavesZeroToOne() {
        assertEquals(1f, HomeState.gaugeFraction(2000L, 1000L), 0f)
    }

    @Test
    fun stateGaugeUsesItsOwnNumbers() {
        val s = HomeState.from(DustSummary(dustFiles = 2, dustBytes = 300L, totalBytes = 1200L), emptyList(), emptyList())
        assertEquals(0.25f, s.dustFraction, 0.0001f)
        assertEquals(0f, HomeState.EMPTY.dustFraction, 0f)
    }

    @Test
    fun totalFilesIsTheSumOfCategoryCountsAndEveryCategoryIsPresent() {
        val usage = listOf(
            CategoryUsage(FileCategory.IMAGES, 5, 100L),
            CategoryUsage(FileCategory.PDFS, 2, 50L),
        )
        val s = HomeState.from(DustSummary(0, 0L, 150L), usage, emptyList())
        assertEquals(7, s.totalFiles)
        assertEquals(5, s.counts[FileCategory.IMAGES])
        assertEquals(0, s.counts[FileCategory.VIDEOS])
        assertEquals(FileCategory.values().size, s.counts.size)
    }
}
