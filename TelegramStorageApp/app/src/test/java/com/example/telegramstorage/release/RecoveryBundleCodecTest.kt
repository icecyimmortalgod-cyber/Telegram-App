package com.example.telegramstorage.release

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RecoveryBundleCodecTest {
    @Test fun roundTripKeepsWrappedHeaderAndSealedIndex() {
        val header = byteArrayOf(1, 2, 3, 4)
        val index = byteArrayOf(9, 8, 7)
        val decoded = RecoveryBundleCodec.decode(RecoveryBundleCodec.encode(header, index))
        assertArrayEquals(header, decoded.wrappedKeyHeader)
        assertArrayEquals(index, decoded.sealedIndex)
    }

    @Test fun rejectsWrongMagicAndTruncatedData() {
        assertThrows(Exception::class.java) { RecoveryBundleCodec.decode(byteArrayOf(1, 2, 3, 4)) }
        assertThrows(Exception::class.java) { RecoveryBundleCodec.decode(byteArrayOf(0x56, 0x52, 0x42, 0x31, 0, 0, 0, 5, 1)) }
    }
}
