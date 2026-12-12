package com.example.telegramstorage.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class FileNamesTest {
    private val dir: File = Files.createTempDirectory("filenames-test").toFile()

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun ordinaryNamesAreUntouched() {
        assertEquals("holiday photo (1).jpg", FileNames.sanitize("holiday photo (1).jpg"))
        assertEquals("résumé.pdf", FileNames.sanitize("résumé.pdf"))
    }

    @Test
    fun pathTraversalCannotEscapeTheFolder() {
        for (evil in listOf("../../etc/passwd", "..\\..\\windows\\system32", "/absolute/path.txt", "a/../../b")) {
            val s = FileNames.sanitize(evil)
            assertFalse("$evil -> $s", s.contains('/') || s.contains('\\'))
            assertFalse("$evil -> $s", s.contains(".."))
            assertTrue(s.isNotEmpty())
            // and it really stays inside the directory
            assertEquals(dir.canonicalPath, File(dir, s).parentFile.canonicalPath)
        }
    }

    @Test
    fun reservedAndControlCharactersAreReplaced() {
        val s = FileNames.sanitize("a:b*c?d\"e<f>g|h\u0000i\nj.txt")
        assertFalse(s.any { it in ":*?\"<>|\u0000\n" })
        assertTrue(s.endsWith(".txt"))
    }

    @Test
    fun hiddenFilesAndTrailingDotsAndSpacesAreTrimmed() {
        assertEquals("secret", FileNames.sanitize(".secret"))
        assertEquals("name", FileNames.sanitize("name. . "))
    }

    @Test
    fun emptyNullAndAllJunkBecomeFile() {
        assertEquals("file", FileNames.sanitize(null))
        assertEquals("file", FileNames.sanitize(""))
        assertEquals("file", FileNames.sanitize("   "))
        assertEquals("file", FileNames.sanitize("///"))
        assertEquals("file", FileNames.sanitize("..."))
    }

    @Test
    fun longNamesAreCappedButKeepTheirExtension() {
        val s = FileNames.sanitize("a".repeat(300) + ".jpeg")
        assertTrue(s.length <= 120)
        assertTrue(s.endsWith(".jpeg"))
    }

    @Test
    fun longNamesWithoutAnExtensionAreJustCut() {
        val s = FileNames.sanitize("b".repeat(300))
        assertEquals(120, s.length)
    }

    @Test
    fun multiByteScriptsAndEmojiRespectUtf8ByteLimitWithoutSplittingSurrogates() {
        val hindi = FileNames.sanitize("नमस्ते".repeat(40) + ".pdf")
        assertTrue(hindi.toByteArray(Charsets.UTF_8).size <= 200)
        assertTrue(hindi.endsWith(".pdf"))

        val emoji = FileNames.sanitize("\uD83D\uDE00".repeat(80) + ".png")
        assertTrue(emoji.toByteArray(Charsets.UTF_8).size <= 200)
        assertTrue(emoji.endsWith(".png"))
        // Ensure no dangling UTF-16 surrogate halves were created.
        for (i in emoji.indices) {
            val c = emoji[i]
            if (Character.isHighSurrogate(c)) {
                assertTrue(i + 1 < emoji.length && Character.isLowSurrogate(emoji[i + 1]))
            }
        }
    }

    @Test
    fun bidiOverrideCharactersAreRemovedToPreventExtensionSpoofing() {
        val spoofed = "invoice\u202Efdp.exe"
        val s = FileNames.sanitize(spoofed)
        assertFalse(s.contains('\u202E'))
    }

    @Test
    fun createUniqueNeverReturnsAnExistingFile() {
        val first = FileNames.createUnique(dir, "report.pdf")
        val second = FileNames.createUnique(dir, "report.pdf")
        val third = FileNames.createUnique(dir, "report.pdf")

        assertEquals("report.pdf", first.name)
        assertEquals("report (1).pdf", second.name)
        assertEquals("report (2).pdf", third.name)
        assertTrue(first.exists() && second.exists() && third.exists())
    }

    @Test
    fun createUniqueHandlesNamesWithoutAnExtension() {
        assertEquals("notes", FileNames.createUnique(dir, "notes").name)
        assertEquals("notes (1)", FileNames.createUnique(dir, "notes").name)
    }

    @Test
    fun createUniqueSanitizesTheRequestedName() {
        val f = FileNames.createUnique(dir, "../evil.txt")
        assertEquals(dir.canonicalPath, f.parentFile.canonicalPath)
    }
}
