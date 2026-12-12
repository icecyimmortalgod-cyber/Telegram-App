package com.example.telegramstorage.data

import org.junit.Assert.assertEquals
import org.junit.Test

class FileCategoryTest {
    // ---- by MIME type ----

    @Test
    fun mimeTypesMapToTheirChannel() {
        assertEquals(FileCategory.IMAGES, FileCategory.fromMimeType("image/jpeg"))
        assertEquals(FileCategory.IMAGES, FileCategory.fromMimeType("image/svg+xml"))
        assertEquals(FileCategory.VIDEOS, FileCategory.fromMimeType("video/mp4"))
        assertEquals(FileCategory.PDFS, FileCategory.fromMimeType("application/pdf"))
        assertEquals(FileCategory.DOCUMENTS, FileCategory.fromMimeType("text/plain"))
        assertEquals(FileCategory.DOCUMENTS, FileCategory.fromMimeType("application/msword"))
    }

    @Test
    fun mimeMatchingIgnoresCase() {
        assertEquals(FileCategory.IMAGES, FileCategory.fromMimeType("IMAGE/PNG"))
        assertEquals(FileCategory.PDFS, FileCategory.fromMimeType("Application/PDF"))
    }

    @Test
    fun unknownOrMissingMimeTypeIsOther() {
        assertEquals(FileCategory.OTHER, FileCategory.fromMimeType(null))
        assertEquals(FileCategory.OTHER, FileCategory.fromMimeType(""))
        assertEquals(FileCategory.OTHER, FileCategory.fromMimeType("audio/mpeg"))
        assertEquals(FileCategory.OTHER, FileCategory.fromMimeType("font/woff2"))
    }

    @Test
    fun pdfIsNotSwallowedByTheGenericApplicationRule() {
        // the generic application rule gives DOCUMENTS, but PDF must be checked first.
        assertEquals(FileCategory.PDFS, FileCategory.fromMimeType("application/pdf"))
    }

    /** Characterisation: every application MIME type lands in DOCUMENTS, archives and APKs included. */
    @Test
    fun archivesAndApksCurrentlyCountAsDocumentsByMimeType() {
        assertEquals(FileCategory.DOCUMENTS, FileCategory.fromMimeType("application/zip"))
        assertEquals(FileCategory.DOCUMENTS, FileCategory.fromMimeType("application/vnd.android.package-archive"))
    }

    // ---- by file extension ----

    @Test
    fun extensionsMapToTheirChannel() {
        assertEquals(FileCategory.IMAGES, FileCategory.fromExtension("IMG_0001.JPG"))
        assertEquals(FileCategory.IMAGES, FileCategory.fromExtension("photo.heic"))
        assertEquals(FileCategory.VIDEOS, FileCategory.fromExtension("clip.MOV"))
        assertEquals(FileCategory.VIDEOS, FileCategory.fromExtension("clip.3gp"))
        assertEquals(FileCategory.PDFS, FileCategory.fromExtension("invoice.pdf"))
        assertEquals(FileCategory.DOCUMENTS, FileCategory.fromExtension("notes.docx"))
        assertEquals(FileCategory.DOCUMENTS, FileCategory.fromExtension("data.csv"))
        assertEquals(FileCategory.DOCUMENTS, FileCategory.fromExtension("book.epub"))
    }

    @Test
    fun unknownOrMissingExtensionIsOther() {
        assertEquals(FileCategory.OTHER, FileCategory.fromExtension(null))
        assertEquals(FileCategory.OTHER, FileCategory.fromExtension(""))
        assertEquals(FileCategory.OTHER, FileCategory.fromExtension("README"))
        assertEquals(FileCategory.OTHER, FileCategory.fromExtension("backup.zip"))
        assertEquals(FileCategory.OTHER, FileCategory.fromExtension("song.mp3"))
    }

    @Test
    fun onlyTheLastExtensionCounts() {
        assertEquals(FileCategory.OTHER, FileCategory.fromExtension("photo.jpg.zip"))
        assertEquals(FileCategory.PDFS, FileCategory.fromExtension("archive.zip.pdf"))
    }

    @Test
    fun aNameThatMerelyContainsAnExtensionIsNotMatched() {
        assertEquals(FileCategory.OTHER, FileCategory.fromExtension("pdf"))
        assertEquals(FileCategory.OTHER, FileCategory.fromExtension("my.pdf.bak"))
    }
}
