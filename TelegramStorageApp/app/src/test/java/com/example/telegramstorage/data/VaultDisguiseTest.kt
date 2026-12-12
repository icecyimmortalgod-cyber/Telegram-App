package com.example.telegramstorage.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultDisguiseTest {

    @Test
    fun newNamesArePlainDatFilesWithNoEncHint() {
        val blob = VaultDisguise.newBlobName()
        val backup = VaultDisguise.newBackupName()
        assertTrue(blob, Regex("^[a-z0-9]{16}\\.dat$").matches(blob))
        assertTrue(backup, Regex("^[a-z0-9]{20}\\.dat$").matches(backup))
        assertFalse(blob.contains(".enc"))
        assertTrue(VaultDisguise.isBlobName(blob))
        assertFalse(VaultDisguise.isBackupName(blob))
        assertTrue(VaultDisguise.isBackupName(backup))
        assertFalse(VaultDisguise.isBlobName(backup))
    }

    @Test
    fun namesDoNotRepeat() {
        val names = HashSet<String>()
        repeat(5_000) { assertTrue(names.add(VaultDisguise.newBlobName())) }
    }

    @Test
    fun backupsAreFoundInBothOldAndNewStyle() {
        assertTrue(VaultDisguise.isBackupMessage(null, VaultDisguise.newBackupName()))
        assertTrue(VaultDisguise.isBackupMessage(VAULT_BACKUP_CAPTION_MARKER, "abcdefghijklmnopqrstuvwx"))
        assertFalse(VaultDisguise.isBackupMessage(null, VaultDisguise.newBlobName()))
        assertFalse(VaultDisguise.isBackupMessage("holiday", VaultDisguise.newBackupName()))
        assertFalse(VaultDisguise.isBackupMessage(VAULT_CAPTION_MARKER, "x.enc"))
    }

    @Test
    fun vaultDocumentsAreRecognisedButOrdinaryFilesAreNot() {
        assertTrue(VaultDisguise.isVaultDocument(VAULT_CAPTION_MARKER, "5745beb9-b0ee-43cd-bc2b-cee598ef729c.enc"))
        assertTrue(VaultDisguise.isVaultDocument("", VaultDisguise.newBlobName()))
        assertFalse(VaultDisguise.isVaultDocument("", "report.dat"))
        assertFalse(VaultDisguise.isVaultDocument("My caption", VaultDisguise.newBlobName()))
        assertFalse(VaultDisguise.isVaultDocument(null, "photo.jpg"))
    }

    @Test
    fun onlyOldFileLabelsAreCleanedAndOldBackupsKeptUntilReplaced() {
        assertTrue(VaultDisguise.needsCaptionCleanup("#tgs-vault"))
        assertFalse(VaultDisguise.needsCaptionCleanup(VAULT_BACKUP_CAPTION_MARKER))
        assertFalse(VaultDisguise.needsCaptionCleanup(""))
        assertTrue(VaultDisguise.isLegacyBackup(VAULT_BACKUP_CAPTION_MARKER))
        assertFalse(VaultDisguise.isLegacyBackup("#tgs-vault"))
    }

    @Test
    fun channelIsNeutralAndOldTitleIsStillRecognised() {
        assertEquals("TG Storage - Data", VaultDisguise.CHANNEL_TITLE)
        assertFalse(VaultDisguise.CHANNEL_TITLE.contains("Vault"))
        assertEquals("", VaultDisguise.CHANNEL_DESCRIPTION)
        assertTrue(VaultDisguise.isVaultChannelTitle("TG Storage - Vault"))
        assertTrue(VaultDisguise.isVaultChannelTitle("TG Storage - Data"))
        assertFalse(VaultDisguise.isVaultChannelTitle("TG Storage - Photos"))
    }
}
