package com.example.telegramstorage.vault.panic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileInputStream
import java.nio.file.Files

class SecureTempDirTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun newDir(): File = File(tmp.root, "vault_tmp")

    @Test fun newFileCreatesTheDirectoryAndTheFile() {
        val dir = newDir()
        val f = SecureTempDir(dir).newFile("video")
        assertTrue(f.isFile)
        assertEquals(dir.canonicalPath, f.parentFile!!.canonicalPath)
    }

    @Test fun prefixShorterThanThreeIsRejected() {
        try {
            SecureTempDir(newDir()).newFile("ab")
            fail("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
        }
    }

    @Test fun prefixCannotEscapeTheDirectory() {
        val dir = newDir()
        val f = SecureTempDir(dir).newFile("../../evil")
        assertEquals(dir.canonicalPath, f.parentFile!!.canonicalPath)
    }

    @Test fun wipeAllDeletesEveryFileAndKeepsTheDirectory() {
        val dir = newDir()
        val td = SecureTempDir(dir)
        repeat(3) { td.newFile("clip").writeBytes(ByteArray(1000) { 9 }) }
        val report = td.wipeAll()
        assertEquals(3, report.wiped)
        assertEquals(0, report.failed)
        assertEquals(0, dir.listFiles()!!.size)
        assertTrue(dir.isDirectory)
    }

    @Test fun wipeAllOnMissingOrEmptyDirectoryIsFine() {
        val report = SecureTempDir(newDir()).wipeAll()
        assertEquals(0, report.wiped)
        assertEquals(0, report.failed)
    }

    @Test fun contentIsOverwrittenWithZerosBeforeDelete() {
        assumeTrue("needs POSIX unlink semantics", !System.getProperty("os.name").orEmpty().lowercase().contains("win"))
        val td = SecureTempDir(newDir())
        val f = td.newFile("secret")
        val size = 200_000 // more than one internal chunk
        f.writeBytes(ByteArray(size) { 0x5A })
        FileInputStream(f).use { held ->
            td.wipeAll()
            assertFalse(f.exists())
            // The held descriptor still sees the inode: it must now contain only zeros.
            val data = held.readBytes()
            assertEquals(size, data.size)
            assertTrue(data.all { it.toInt() == 0 })
        }
    }

    @Test fun emptyFilesAreDeleted() {
        val td = SecureTempDir(newDir())
        val f = td.newFile("empty")
        td.wipeAll()
        assertFalse(f.exists())
    }

    @Test fun nestedDirectoriesAreWipedToo() {
        val dir = newDir()
        val nested = File(dir, "a/b").also { it.mkdirs() }
        File(nested, "x.bin").writeBytes(ByteArray(10) { 1 })
        val report = SecureTempDir(dir).wipeAll()
        assertEquals(0, report.failed)
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test fun symlinkIsRemovedButItsTargetIsNeverTouched() {
        val outside = tmp.newFile("outside.bin").also { it.writeBytes(ByteArray(50) { 7 }) }
        val dir = newDir().also { it.mkdirs() }
        val link = File(dir, "link.tmp")
        try {
            Files.createSymbolicLink(link.toPath(), outside.toPath())
        } catch (e: Exception) {
            assumeTrue("symlinks not supported here", false)
        }
        SecureTempDir(dir).wipeAll()
        assertFalse(link.exists())
        assertTrue(outside.exists())
        assertTrue(outside.readBytes().all { it.toInt() == 7 })
    }
}
