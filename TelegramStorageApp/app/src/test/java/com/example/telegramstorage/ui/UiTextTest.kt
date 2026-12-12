package com.example.telegramstorage.ui

import com.example.telegramstorage.R
import com.example.telegramstorage.api.TdError
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class UiTextTest {

    @Test
    fun ofKeepsTheResourceIdAndArguments() {
        assertEquals(UiText.Res(7, listOf("x", 3)), UiText.of(7, "x", 3))
        assertEquals(UiText.Res(7, emptyList()), UiText.of(7))
    }

    @Test
    fun pluralUsesTheCountAsTheDefaultArgument() {
        assertEquals(UiText.Plural(9, 4, listOf(4)), UiText.plural(9, 4))
        assertEquals(UiText.Plural(9, 4, listOf("a", 4)), UiText.plural(9, 4, "a", 4))
    }

    @Test
    fun displayReasonPrefersTelegramsMessageThenTheExceptionsOwn() {
        assertEquals("FLOOD_WAIT_5", TdError(420, "FLOOD_WAIT_5").displayReason())
        assertEquals("disk full", IOException("disk full").displayReason())
    }

    @Test
    fun displayReasonFallsBackToTheClassNameWhenThereIsNoMessage() {
        assertEquals("IllegalStateException", IllegalStateException().displayReason())
    }

    @Test
    fun displayTextPrefersTheAppsOwnTranslatableTextOverTheEnglishMessage() {
        val own = UiText.of(R.string.error_cannot_open_file)
        assertEquals(own, TdError(-1, "Cannot open the selected file", own).displayText())
    }

    @Test
    fun displayTextShowsTelegramsMessageAsItIsWhenThereIsNoOwnText() {
        assertEquals(UiText.Raw("FLOOD_WAIT_5"), TdError(420, "FLOOD_WAIT_5").displayText())
        assertEquals(UiText.Raw("disk full"), IOException("disk full").displayText())
    }

    @Test
    fun displayTextFallsBackToTheGenericLineWhenThereIsNoMessage() {
        assertEquals(UiText.of(R.string.error_unknown), IllegalStateException().displayText())
    }

    @Test
    fun theTelegramTextOfAnErrorIsKeptEvenWhenItCarriesATranslation() {
        // Logs and the retry policy read errorMessage; the screen reads uiText.
        val e = TdError(-2, "Waiting for Wi-Fi.", UiText.of(R.string.upload_wifi_required))
        assertEquals("Waiting for Wi-Fi.", e.errorMessage)
        assertEquals("Waiting for Wi-Fi.", e.message)
    }
}
