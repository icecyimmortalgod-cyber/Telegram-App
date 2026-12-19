package com.example.telegramstorage.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PrivateIndexBackupFormatTest {
    private val row = PrivateIndexEntry(
        id = 9L, messageId = 77L, chatId = -1001234L, labels = "size:large anatomy:tits",
        score = 0.75f, durationMs = 4200L, indexedAt = 1_700_000_000_000L, thumbPath = "/some/thumb.jpg", scannerVersion = 3,
    )

    @Test fun rowRoundTripsWithoutTheIdOrThumbnail() {
        val back = PrivateIndexBackupFormat.decode(PrivateIndexBackupFormat.encode(row))!!
        assertEquals(row.copy(id = 0L, thumbPath = null), back)
    }

    @Test fun backupNeverHoldsAFilePath() {
        val text = String(PrivateIndexBackupFormat.encode(row), Charsets.UTF_8)
        assertEquals(false, text.contains("thumb"))
    }

    @Test fun anEmptyLabelListSurvives() {
        val back = PrivateIndexBackupFormat.decode(PrivateIndexBackupFormat.encode(row.copy(labels = "")))!!
        assertEquals("", back.labels)
    }

    @Test fun damagedRowsAreRejected() {
        assertNull(PrivateIndexBackupFormat.decode("not a row".toByteArray()))
        assertNull(PrivateIndexBackupFormat.decode("a\tb\tc\td\te\tf\tg".toByteArray()))
        assertNull(PrivateIndexBackupFormat.decode(ByteArray(0)))
    }
}
