package com.example.telegramstorage.vault.keys

/** Sink for sending optional Vault unlock-failure security alerts without coupling keys to data layer. */
fun interface UnlockAlertSink {
    suspend fun sendVaultSecurityAlert(failedCount: Int, atWallMs: Long)
}
