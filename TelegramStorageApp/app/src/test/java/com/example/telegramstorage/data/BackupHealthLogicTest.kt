package com.example.telegramstorage.data

import org.junit.Assert.assertEquals
import org.junit.Test

class BackupHealthLogicTest {

    private fun classify(
        exists: Boolean = true,
        hasFile: Boolean = true,
        kind: RemoteKind = RemoteKind.DOCUMENT,
        remote: Long = 100,
        recorded: Long = 100,
    ) = BackupHealthLogic.classify(exists, hasFile, kind, remote, recorded)

    @Test
    fun aDeletedMessageIsMissing() {
        assertEquals(HealthStatus.MISSING, classify(exists = false, hasFile = false))
    }

    @Test
    fun aMessageWithoutAFileCannotBeOpened() {
        assertEquals(HealthStatus.NO_FILE, classify(hasFile = false))
    }

    @Test
    fun aMatchingDocumentIsOk() {
        assertEquals(HealthStatus.OK, classify())
    }

    @Test
    fun aDifferentSizeOfADocumentOrVideoIsFlagged() {
        assertEquals(HealthStatus.SIZE_CHANGED, classify(remote = 90))
        assertEquals(HealthStatus.SIZE_CHANGED, classify(kind = RemoteKind.VIDEO, remote = 90))
    }

    @Test
    fun photosAreNeverComparedBySizeBecauseTelegramRecompressesThem() {
        assertEquals(HealthStatus.OK, classify(kind = RemoteKind.PHOTO, remote = 10, recorded = 5000))
    }

    @Test
    fun unknownSizesAreNotFlagged() {
        assertEquals(HealthStatus.OK, classify(remote = 0))
        assertEquals(HealthStatus.OK, classify(recorded = 0))
    }

    @Test
    fun lostFilesAreListedBeforeSizeDifferences() {
        val order = listOf(HealthStatus.SIZE_CHANGED, HealthStatus.MISSING, HealthStatus.NO_FILE)
            .sortedBy { BackupHealthLogic.severity(it) }
        assertEquals(listOf(HealthStatus.MISSING, HealthStatus.NO_FILE, HealthStatus.SIZE_CHANGED), order)
    }
}
