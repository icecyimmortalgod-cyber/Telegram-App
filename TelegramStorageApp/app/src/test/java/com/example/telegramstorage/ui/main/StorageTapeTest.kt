package com.example.telegramstorage.ui.main

import org.junit.Assert.assertEquals
import org.junit.Test

class StorageTapeTest {
    @Test fun nothingStored_leavesEveryDotEmpty() {
        assertEquals(List(4) { -1 }, StorageTapeView.dotOwners(listOf(0L, 0L), 4))
    }

    @Test fun dotsFollowEachSizesShare_andEmptyTypesGetNone() {
        assertEquals(listOf(0, 0, 0, 2), StorageTapeView.dotOwners(listOf(300L, 0L, 100L), 4))
    }
}
