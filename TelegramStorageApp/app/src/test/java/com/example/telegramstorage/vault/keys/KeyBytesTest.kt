package com.example.telegramstorage.vault.keys

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class KeyBytesTest {
    @Test fun utf8EncodesTextAndLeavesTheInputAlone() {
        val chars = "päss wörd✓".toCharArray()
        val copy = chars.copyOf()
        val bytes = KeyBytes.utf8(chars)
        assertEquals("päss wörd✓", String(bytes, Charsets.UTF_8))
        assertArrayEquals(copy, chars)
    }

    @Test fun wipeZeroesAndIgnoresNulls() {
        val a = byteArrayOf(1, 2, 3)
        KeyBytes.wipe(a, null)
        assertArrayEquals(ByteArray(3), a)
    }

    @Test fun concatJoinsInOrder() {
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), KeyBytes.concat(byteArrayOf(1, 2), byteArrayOf(), byteArrayOf(3, 4)))
    }

    @Test fun intToBytesIsBigEndian() {
        assertArrayEquals(byteArrayOf(0, 1, 0x02, 0x03), KeyBytes.intToBytes(0x00010203))
    }
}
