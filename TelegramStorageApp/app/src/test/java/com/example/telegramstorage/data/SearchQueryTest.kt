package com.example.telegramstorage.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchQueryTest {
    @Test
    fun plainTextIsOnlyTrimmed() = assertEquals("holiday photo", escapeLike("  holiday photo "))

    @Test
    fun likeWildcardsAreEscapedSoTheyMatchLiterally() {
        assertEquals("50\\% off", escapeLike("50% off"))
        assertEquals("a\\_b", escapeLike("a_b"))
    }

    @Test
    fun theEscapeCharacterIsEscapedFirst() = assertEquals("a\\\\b\\%", escapeLike("a\\b%"))
}
