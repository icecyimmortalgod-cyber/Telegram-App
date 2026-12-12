package com.example.telegramstorage.vault.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

class CryptoStreamsTest {

    @Test fun nonClosingOutputStreamForwardsBytesAndOnlyFlushesOnClose() {
        var closed = false
        var flushes = 0
        val target = object : ByteArrayOutputStream() {
            override fun close() {
                closed = true
            }

            override fun flush() {
                flushes++
            }
        }
        val wrapper = NonClosingOutputStream(target)
        wrapper.write(1)
        wrapper.write(byteArrayOf(2, 3, 4, 5), 1, 2) // writes 3 and 4
        wrapper.close()
        wrapper.close()

        assertArrayEquals(byteArrayOf(1, 3, 4), target.toByteArray())
        assertFalse("the destination must stay open", closed)
        assertTrue("close must flush", flushes >= 1)
    }

    @Test fun sourceTrackingCountsBytesAcrossBothReadMethods() {
        val tracker = SourceTrackingInputStream(ByteArrayInputStream(ByteArray(10) { it.toByte() }))
        assertEquals(0L, tracker.bytesRead)
        tracker.read()
        assertEquals(1L, tracker.bytesRead)
        tracker.read(ByteArray(4), 0, 4)
        assertEquals(5L, tracker.bytesRead)
        while (tracker.read(ByteArray(64), 0, 64) >= 0) {
            // drain
        }
        assertEquals(10L, tracker.bytesRead)
        assertEquals("end of stream adds nothing", -1, tracker.read())
        assertEquals(10L, tracker.bytesRead)
        assertNull(tracker.failure)
    }

    @Test fun sourceTrackingRemembersTheSourcesOwnException() {
        val boom = IOException("disk gone")
        val tracker = SourceTrackingInputStream(object : InputStream() {
            override fun read(): Int = throw boom

            override fun read(b: ByteArray, off: Int, len: Int): Int = throw boom
        })
        try {
            tracker.read(ByteArray(8), 0, 8)
            fail("must rethrow")
        } catch (e: IOException) {
            assertSame(boom, e)
        }
        assertNotNull(tracker.failure)
        assertSame(boom, tracker.failure)
    }

    @Test fun sourceTrackingCloseClosesTheSource() {
        var closed = false
        val tracker = SourceTrackingInputStream(object : ByteArrayInputStream(ByteArray(1)) {
            override fun close() {
                closed = true
            }
        })
        tracker.close()
        assertTrue(closed)
    }
}
