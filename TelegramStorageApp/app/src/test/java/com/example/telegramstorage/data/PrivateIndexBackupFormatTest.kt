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

    @Test fun aCutShortWriteDamagesOnlyItsOwnLine() {
        // The first write is whole, the second was cut off by a crash (it had already written its newline), a third came later.
        val text = PrivateIndexBackupFormat.frame("gcm:aaa:bbb") + "\ngcm:cu" + PrivateIndexBackupFormat.frame("gcm:ccc:ddd")
        assertEquals(listOf("gcm:aaa:bbb", "gcm:cu", "gcm:ccc:ddd"), PrivateIndexBackupFormat.lines(text))
    }

    @Test fun aTailFromTheOldFormatWithNoNewlineDoesNotSwallowTheNextLine() {
        // Old files ended every line with a newline, but a crash could still leave a tail without one.
        val text = "gcm:aaa:bbb\ngcm:cu" + PrivateIndexBackupFormat.frame("gcm:ccc:ddd")
        assertEquals(listOf("gcm:aaa:bbb", "gcm:cu", "gcm:ccc:ddd"), PrivateIndexBackupFormat.lines(text))
    }

    @Test fun blankLinesAndAnOldTrailingNewlineAreIgnored() {
        assertEquals(listOf("x", "y"), PrivateIndexBackupFormat.lines("x\ny\n"))
        assertEquals(emptyList<String>(), PrivateIndexBackupFormat.lines(""))
    }
}
