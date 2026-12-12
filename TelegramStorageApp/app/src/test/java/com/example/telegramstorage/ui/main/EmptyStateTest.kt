package com.example.telegramstorage.ui.main

import org.junit.Assert.assertEquals
import org.junit.Test

class EmptyStateTest {
    @Test
    fun noSearchTextMeansTheCategoryIsEmpty() {
        assertEquals(EmptyState.NO_FILES, emptyStateFor(""))
        assertEquals(EmptyState.NO_FILES, emptyStateFor("   "))
    }

    @Test
    fun anySearchTextMeansNoMatches() {
        assertEquals(EmptyState.NO_MATCHES, emptyStateFor("invoice"))
        assertEquals(EmptyState.NO_MATCHES, emptyStateFor("  a "))
        assertEquals(EmptyState.NO_MATCHES, emptyStateFor("%"))
    }
}
