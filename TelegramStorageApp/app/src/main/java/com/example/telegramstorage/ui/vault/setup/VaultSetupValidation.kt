package com.example.telegramstorage.ui.vault.setup

import com.example.telegramstorage.vault.VaultPolicy

/** Pure validation shared by setup UI and JVM tests. */
object VaultSetupValidation {
    fun validate(passphrase: CharArray, confirmation: CharArray): String? = when {
        passphrase.size < VaultPolicy.MIN_PASSPHRASE_LENGTH ->
            "Use at least ${VaultPolicy.MIN_PASSPHRASE_LENGTH} characters."
        !passphrase.contentEquals(confirmation) -> "The passphrases do not match."
        else -> null
    }
}
