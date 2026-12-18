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

class SourceTagNameTest {
    @Test fun whatsappFileNames() {
        assertEquals("WhatsApp", SourceTag.fromFileName("IMG-20260101-WA0007.jpg"))
        assertEquals("WhatsApp", SourceTag.fromFileName("WhatsApp Image 2026-01-01 at 10.00.00.jpeg"))
    }
    @Test fun cameraFileNames() {
        assertEquals("Camera", SourceTag.fromFileName("IMG_20260101_101010.jpg"))
        assertEquals("Camera", SourceTag.fromFileName("PXL_20260101_101010123.mp4"))
        assertEquals("Camera", SourceTag.fromFileName("DSC01234.JPG"))
    }
    @Test fun screenshotAndRecordingNames() {
        assertEquals("Screenshots", SourceTag.fromFileName("Screenshot_20260101-101010.png"))
        assertEquals("Recordings", SourceTag.fromFileName("Screen_Recording_20260101.mp4"))
    }
    @Test fun plainNamesGiveNull() {
        assertNull(SourceTag.fromFileName("holiday.jpg"))
        assertNull(SourceTag.fromFileName(null))
    }
    @Test fun folderBeatsWeakCameraNameHint() {
        assertEquals("My scans", SourceTag.resolve("Pictures/my_scans", "IMG_2026.jpg"))
    }
}

class SourceCaptionRewriteTest {
    @Test fun addsTheLineBeforeTheHash() {
        assertEquals("a.jpg\nTaken: x\nSource: Camera\nSHA-256: ab", SourceTag.captionWithSource("a.jpg\nTaken: x\nSHA-256: ab", "Camera"))
    }
    @Test fun replacesAnOldLine() {
        assertEquals("Source: Snapchat\nSHA-256: ab", SourceTag.captionWithSource("Source: Camera\nSHA-256: ab", "Snapchat"))
    }
    @Test fun removesTheLine() {
        assertEquals("SHA-256: ab", SourceTag.captionWithSource("Source: Camera\nSHA-256: ab", null))
    }
    @Test fun appendsWhenThereIsNoHash() {
        assertEquals("Source: Camera", SourceTag.captionWithSource(null, "Camera"))
    }
}
