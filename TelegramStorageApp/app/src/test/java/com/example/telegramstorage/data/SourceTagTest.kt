package com.example.telegramstorage.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SourceTagTest {
    @Test fun camera() = assertEquals("Camera", SourceTag.resolve("DCIM/Camera/"))
    @Test fun screenshots() = assertEquals("Screenshots", SourceTag.resolve("Pictures/Screenshots/"))
    @Test fun screenshotByName() = assertEquals("Screenshots", SourceTag.resolve("Pictures", "Screenshot_20260101.png"))
    @Test fun recordingsFolder() = assertEquals("Recordings", SourceTag.resolve("Movies/ScreenRecorder/"))
    @Test fun recordingsBeatCamera() = assertEquals("Recordings", SourceTag.resolve("DCIM/Camera/Screen Recordings"))
    @Test fun recordingByName() = assertEquals("Recordings", SourceTag.resolve("Movies", "Screen_Recording_1.mp4"))
    @Test fun snapchat() = assertEquals("Snapchat", SourceTag.resolve("Pictures/Snapchat/"))
    @Test fun whatsapp() = assertEquals("WhatsApp", SourceTag.resolve("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images"))
    @Test fun instagram() = assertEquals("Instagram", SourceTag.resolve("Pictures/Instagram"))
    @Test fun telegramFolder() = assertEquals("Telegram", SourceTag.resolve("Pictures/Telegram"))
    @Test fun downloads() = assertEquals("Downloads", SourceTag.resolve("Download/"))
    @Test fun documents() = assertEquals("Documents", SourceTag.resolve("Documents/"))
    @Test fun unknownFolderUsesItsName() = assertEquals("My scans", SourceTag.resolve("Pictures/my_scans"))
    @Test fun genericFolderGivesNull() = assertNull(SourceTag.resolve("Pictures/"))
    @Test fun emptyGivesNull() = assertNull(SourceTag.resolve(null, null))
    @Test fun windowsSeparators() = assertEquals("Snapchat", SourceTag.resolve("Pictures\\Snapchat"))
    @Test fun cleanCutsAndStripsControls() {
        assertEquals("ab", SourceTag.clean("a\nb"))
        assertEquals(SourceTag.MAX_LENGTH, SourceTag.clean("x".repeat(100))!!.length)
        assertNull(SourceTag.clean("  \n "))
    }
    @Test fun documentIdFolder() {
        assertEquals("DCIM/Camera", SourceTag.folderOfDocumentId("primary:DCIM/Camera/IMG_1.jpg"))
        assertNull(SourceTag.folderOfDocumentId("primary:IMG_1.jpg"))
        assertNull(SourceTag.folderOfDocumentId(null))
    }
}

class SourceCaptionTest {
    @Test fun parsesSourceLine() {
        assertEquals("Camera", parseSource("Source: Camera"))
        assertNull(parseSource("Taken: 2026-01-01"))
        assertNull(parseSource("Source:    "))
    }
}
