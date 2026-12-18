package com.example.telegramstorage.backup

import com.example.telegramstorage.data.PrivateIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateFoldersTest {
    private val paths = listOf("DCIM/Hidden/")

    @Test fun relativePathInsideFolderMatches() {
        assertTrue(PrivateFolders.matches(paths, "DCIM/Hidden/", null))
        assertTrue(PrivateFolders.matches(paths, "DCIM/Hidden/Trips/", null))
        assertTrue(PrivateFolders.matches(paths, "dcim/hidden", null))
    }

    @Test fun siblingFolderWithSamePrefixDoesNotMatch() {
        assertFalse(PrivateFolders.matches(paths, "DCIM/HiddenStuff/", null))
        assertFalse(PrivateFolders.matches(paths, "DCIM/Camera/", null))
    }

    @Test fun fullPathMatchesOnOlderAndroid() {
        assertTrue(PrivateFolders.matches(paths, null, "/storage/emulated/0/DCIM/Hidden/a.mp4"))
        assertFalse(PrivateFolders.matches(paths, null, "/storage/emulated/0/DCIM/Camera/a.mp4"))
    }

    @Test fun noPrivateFoldersNeverMatches() {
        assertFalse(PrivateFolders.matches(emptyList(), "DCIM/Hidden/", "/x/DCIM/Hidden/a.mp4"))
    }

    @Test fun identityHashIsStableAndSensitive() {
        val a = PrivateIdentity.hash("content://x/1", 100L, 5L)
        assertEquals(a, PrivateIdentity.hash("content://x/1", 100L, 5L))
        assertNotEquals(a, PrivateIdentity.hash("content://x/1", 101L, 5L))
        assertNotEquals(a, PrivateIdentity.hash("content://x/1", 100L, 6L))
        assertEquals(64, a.length)
    }
}
