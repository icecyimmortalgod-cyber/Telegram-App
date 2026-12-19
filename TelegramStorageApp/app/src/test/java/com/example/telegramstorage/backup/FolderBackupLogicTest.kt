package com.example.telegramstorage.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderBackupLogicTest {
    private fun e(id: String, name: String = "$id.jpg", mime: String = "image/jpeg", size: Long = 100, lm: Long = 0) =
        FolderEntry(id, name, mime, size, lm)

    private val now = 1_000_000L

    @Test fun skipsHiddenPartialEmptyAndHugeFiles() {
        assertFalse(FolderBackupLogic.isBackupCandidate(e("a", name = ".nomedia")))
        assertFalse(FolderBackupLogic.isBackupCandidate(e("a", name = "movie.mp4.crdownload")))
        assertFalse(FolderBackupLogic.isBackupCandidate(e("a", size = 0)))
        assertFalse(FolderBackupLogic.isBackupCandidate(e("a", size = FolderBackupLogic.MAX_FILE_BYTES + 1)))
        assertFalse(FolderBackupLogic.isBackupCandidate(e("a", mime = "vnd.android.document/directory")))
        assertTrue(FolderBackupLogic.isBackupCandidate(e("a")))
    }

    @Test fun privateFolderKeepsHiddenVideosButNotSystemFiles() {
        assertTrue(FolderBackupLogic.isPrivateCandidate(e("a", name = ".clip.mp4", mime = "video/mp4")))
        assertFalse(FolderBackupLogic.isPrivateCandidate(e("a", name = ".nomedia")))
        assertFalse(FolderBackupLogic.isPrivateCandidate(e("a", name = ".trashed-1700000000-a.mp4", mime = "video/mp4")))
        assertFalse(FolderBackupLogic.isPrivateCandidate(e("a", name = "movie.mp4.crdownload")))
        assertFalse(FolderBackupLogic.isPrivateCandidate(e("a", size = FolderBackupLogic.MAX_FILE_BYTES + 1)))
    }

    @Test fun oversizedAndPartialFilesAreReportedAsLeftBehind() {
        assertTrue(FolderBackupLogic.isLeftBehind(e("a", name = "big.mp4", mime = "video/mp4", size = FolderBackupLogic.MAX_FILE_BYTES + 1)))
        assertTrue(FolderBackupLogic.isLeftBehind(e("a", name = "movie.mp4.part")))
        assertFalse(FolderBackupLogic.isLeftBehind(e("a", name = ".nomedia")))
        assertFalse(FolderBackupLogic.isLeftBehind(e("a", name = ".clip.mp4", mime = "video/mp4")))
        assertFalse(FolderBackupLogic.isLeftBehind(e("a", mime = "vnd.android.document/directory", size = FolderBackupLogic.MAX_FILE_BYTES + 1)))
    }

    @Test fun selectsOldestFirstAtOrAfterWatermark() {
        val list = listOf(e("c", lm = 300), e("a", lm = 100), e("b", lm = 200))
        assertEquals(listOf("b", "c"), FolderBackupLogic.select(list, 200, now).map { it.docId })
    }

    @Test fun fileWithTheWatermarkTimestampIsNotSkipped() {
        val list = listOf(e("a", lm = 500), e("b", lm = 500))
        assertEquals(listOf("a", "b"), FolderBackupLogic.select(list, 500, now).map { it.docId })
    }

    @Test fun freshFilesWaitUntilSettled() {
        val list = listOf(e("old", lm = now - 60_000), e("fresh", lm = now - 1_000))
        assertEquals(listOf("old"), FolderBackupLogic.select(list, 0, now).map { it.docId })
    }

    @Test fun respectsTheBatchLimit() {
        val list = (1..10).map { e("f$it", lm = it.toLong()) }
        assertEquals(3, FolderBackupLogic.select(list, 0, now, limit = 3).size)
    }

    @Test fun configFiltersByType() {
        val list = listOf(
            e("p", name = "p.jpg", mime = "image/jpeg", lm = 1),
            e("v", name = "v.mp4", mime = "video/mp4", lm = 2),
            e("d", name = "d.pdf", mime = "application/pdf", lm = 3),
        )
        val noVideos = FolderConfig(photos = true, videos = false, other = true)
        assertEquals(listOf("p", "d"), FolderBackupLogic.select(list, 0, now, config = noVideos).map { it.docId })
        assertEquals(listOf("v"), FolderBackupLogic.select(list, 0, now, config = FolderConfig(false, true, false)).map { it.docId })
    }

    @Test fun configRoundTrips() {
        val c = FolderConfig(photos = false, videos = true, other = false)
        assertEquals(c, FolderConfig.decode(c.encode()))
        assertEquals(FolderConfig(), FolderConfig.decode(null))
    }

    @Test fun octetStreamFallsBackToTheExtension() {
        assertEquals(com.example.telegramstorage.data.FileCategory.IMAGES, FolderBackupLogic.categoryOf(e("a", name = "x.png", mime = "application/octet-stream")))
    }

    @Test fun watermarkMovesToTheNewestQueuedFileAndNeverBack() {
        assertEquals(300L, FolderBackupLogic.nextWatermark(100, listOf(e("a", lm = 200), e("b", lm = 300))))
        assertEquals(100L, FolderBackupLogic.nextWatermark(100, emptyList()))
        assertEquals(500L, FolderBackupLogic.nextWatermark(500, listOf(e("a", lm = 200))))
    }
}
