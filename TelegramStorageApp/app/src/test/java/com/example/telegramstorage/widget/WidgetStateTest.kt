package com.example.telegramstorage.widget

import org.junit.Assert.assertEquals
import org.junit.Test

class WidgetStateTest {
    @Test
    fun nothingWaitingOrFailedIsAllSafe() = assertEquals(WidgetState.AllSafe, WidgetState.from(0, 0))

    @Test
    fun waitingUploadsAreCounted() = assertEquals(WidgetState.Waiting(12), WidgetState.from(12, 0))

    @Test
    fun failuresWinBecauseTheyNeedTheUser() = assertEquals(WidgetState.Failed(3), WidgetState.from(12, 3))
}
