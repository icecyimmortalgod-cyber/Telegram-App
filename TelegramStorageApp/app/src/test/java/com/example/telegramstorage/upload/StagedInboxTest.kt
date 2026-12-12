package com.example.telegramstorage.upload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StagedInboxTest {
    private val pkg = "com.example.telegramstorage"
    private val id = "123e4567-e89b-12d3-a456-426614174000"

    @Test
    fun aCopyStagedInTheInboxGivesItsFolderName() {
        assertEquals(id, stagedInboxId("content://$pkg.fileprovider/downloads/shared_inbox/$id/photo.jpg", pkg))
    }

    @Test
    fun otherFileProviderFilesAndOtherAppsAreNotInboxCopies() {
        assertNull(stagedInboxId("content://$pkg.fileprovider/downloads/downloads/$id/photo.jpg", pkg))
        assertNull(stagedInboxId("content://com.other.fileprovider/downloads/shared_inbox/$id/photo.jpg", pkg))
        assertNull(stagedInboxId("content://media/external/images/media/42", pkg))
    }

    @Test
    fun aUriWithoutTheFolderAndFileSegmentsIsRejected() {
        assertNull(stagedInboxId("content://$pkg.fileprovider/downloads/shared_inbox/$id", pkg))
        assertNull(stagedInboxId("content://$pkg.fileprovider/", pkg))
    }

    @Test
    fun aFolderNameThatIsNotAUuidNeverLeavesTheInbox() {
        assertNull(stagedInboxId("content://$pkg.fileprovider/downloads/shared_inbox/../x.jpg", pkg))
        assertNull(stagedInboxId("content://$pkg.fileprovider/downloads/shared_inbox/..%2F../x.jpg", pkg))
        assertNull(stagedInboxId("content://$pkg.fileprovider/downloads/shared_inbox/short/x.jpg", pkg))
    }
}
