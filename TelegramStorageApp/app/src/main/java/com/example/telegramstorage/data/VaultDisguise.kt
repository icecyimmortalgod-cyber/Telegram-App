package com.example.telegramstorage.data

import java.security.SecureRandom

/**
 * Makes Vault uploads look like ordinary files when someone scrolls the Telegram channel.
 *
 * Before: every encrypted file carried a visible `#tgs-vault` caption, a `<uuid>.enc` name (shown
 * by Telegram as type "ENC"), and lived in a channel called "TG Storage - Vault" described as
 * "Encrypted Vault storage". All four advertised that the channel holds hidden, encrypted files.
 *
 * Now: no caption at all, a plain random `.dat` name, and a neutral channel name. The app still
 * tells Vault files apart by their exact name shape, which a person scrolling past cannot see:
 * - encrypted files: 16 random lowercase letters/digits + `.dat`
 * - encrypted index backups: 20 random lowercase letters/digits + `.dat`
 *
 * Old uploads (with the caption and `.enc` name) stay fully readable; [needsCaptionCleanup] finds
 * the ones whose caption can be removed in place.
 */
internal object VaultDisguise {
    /** Neutral title for the Vault channel. */
    const val CHANNEL_TITLE = "TG Storage - Data"

    /** Title used by earlier versions; still recognised so the existing channel is found and renamed. */
    const val LEGACY_CHANNEL_TITLE = "TG Storage - Vault"

    /** Description is left empty: any wording would hint at what the channel holds. */
    const val CHANNEL_DESCRIPTION = ""

    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"
    private const val BLOB_NAME_LENGTH = 16
    private const val BACKUP_NAME_LENGTH = 20
    private const val EXTENSION = ".dat"

    private val BLOB_NAME = Regex("^[a-z0-9]{$BLOB_NAME_LENGTH}\\.dat$")
    private val BACKUP_NAME = Regex("^[a-z0-9]{$BACKUP_NAME_LENGTH}\\.dat$")

    private val random = SecureRandom()

    fun isVaultChannelTitle(title: String?): Boolean = title == CHANNEL_TITLE || title == LEGACY_CHANNEL_TITLE

    /** A fresh name for an encrypted Vault file. */
    fun newBlobName(rng: SecureRandom = random): String = randomName(BLOB_NAME_LENGTH, rng)

    /** A fresh name for an encrypted Vault index backup. */
    fun newBackupName(rng: SecureRandom = random): String = randomName(BACKUP_NAME_LENGTH, rng)

    fun isBlobName(name: String?): Boolean = name != null && BLOB_NAME.matches(name)

    fun isBackupName(name: String?): Boolean = name != null && BACKUP_NAME.matches(name)

    /** True for a message that is (new or old style) an encrypted Vault index backup. */
    fun isBackupMessage(caption: String?, fileName: String?): Boolean {
        val lines = captionLines(caption)
        if (VAULT_BACKUP_CAPTION_MARKER in lines) return true
        return lines.isEmpty() && isBackupName(fileName)
    }

    /**
     * True for any Vault document (file or backup, new or old style) that must never show up in the
     * regular library. New-style ones are recognised by name because they have no caption.
     */
    fun isVaultDocument(caption: String?, fileName: String?): Boolean {
        val lines = captionLines(caption)
        if (VAULT_CAPTION_MARKER in lines || VAULT_BACKUP_CAPTION_MARKER in lines) return true
        return lines.isEmpty() && (isBlobName(fileName) || isBackupName(fileName))
    }

    /**
     * True for an old-style encrypted file whose visible `#tgs-vault` caption should be removed.
     * Old backups keep their caption (it is how they are found on restore) until a new-style backup
     * replaces them; see [isLegacyBackup].
     */
    fun needsCaptionCleanup(caption: String?): Boolean = VAULT_CAPTION_MARKER in captionLines(caption)

    /** True for an old-style backup (identified by its caption) that a newer backup has made redundant. */
    fun isLegacyBackup(caption: String?): Boolean = VAULT_BACKUP_CAPTION_MARKER in captionLines(caption)

    private fun captionLines(caption: String?): List<String> =
        caption.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }

    private fun randomName(length: Int, rng: SecureRandom): String {
        val chars = CharArray(length) { ALPHABET[rng.nextInt(ALPHABET.length)] }
        return String(chars) + EXTENSION
    }
}
