package com.example.telegramstorage.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MessageLinkTest {
    @Test
    fun channelIdsLoseTheMinus100PrefixAndUnshiftServerMessageId() {
        assertEquals("https://t.me/c/1234567890/42", messageLink(-1001234567890L, 42L shl 20))
    }

    @Test
    fun nonChannelIdsAndUnshiftedLocalIdsReturnNull() {
        assertNull(messageLink(555L, 7L shl 20))
        assertNull(messageLink(-555L, 7L shl 20))
        assertNull(messageLink(-1_000_000_000_000L, 7L shl 20))
        assertNull(messageLink(-1001234567890L, 42L)) // provisional/local id (< 1 shl 20)
        assertNull(messageLink(-1001234567890L, 0L))
    }
}
