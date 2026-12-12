package com.example.telegramstorage.release

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class FileChunkerTest {
    @Test fun splitsAndReassemblesInOrder() {
        val dir = createTempDir(prefix = "chunk-test-")
        try {
            val source = File(dir, "source.bin").apply { writeBytes(ByteArray(101) { it.toByte() }) }
            val parts = FileChunker.split(source, File(dir, "parts"), partBytes = 32)
            assertEquals(listOf(32L, 32L, 32L, 5L), parts.map { it.bytes })
            val joined = File(dir, "joined.bin")
            assertEquals(source.length(), FileChunker.join(parts, joined))
            assertArrayEquals(source.readBytes(), joined.readBytes())
        } finally { dir.deleteRecursively() }
    }
}
