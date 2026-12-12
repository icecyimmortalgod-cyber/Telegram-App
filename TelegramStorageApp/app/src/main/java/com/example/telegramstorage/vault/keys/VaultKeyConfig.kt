package com.example.telegramstorage.vault.keys

/** Constants of the Vault key layer. */
internal object VaultKeyConfig {
    const val KEY_BYTES = 32

    /** Argon2id minimum parameters for new Vaults (64 MiB memory, 3 iterations, 4 lanes). */
    const val ARGON2_M_COST_KIB = 65_536
    const val ARGON2_T_COST = 3
    const val ARGON2_P_COST = 4
    const val ARGON2_MIN_SALT_BYTES = 16

    /** Legacy v1 PBKDF2-HMAC-SHA256 iteration count (kept for backward-compatible unlocking). */
    const val PBKDF2_ITERATIONS = 600_000

    const val SALT_BYTES = 32

    const val DEVICE_SECRET_ALIAS = "vault_device_secret_v1"
    const val BIOMETRIC_KEY_ALIAS = "vault_biometric_key_v1"

    const val LABEL_DEVICE_BIND = "vault-b/device-bind/v1"
    const val LABEL_AAD_PASSPHRASE = "vault-b/wrap-passphrase/v1"
    const val LABEL_AAD_PASSPHRASE_ARGON2 = "vault-b/wrap-passphrase/argon2id/v2"
    const val LABEL_AAD_RECOVERY = "vault-b/wrap-recovery/v1"
    const val LABEL_RECOVERY_KDF = "vault-b/recovery-key/v1"
}
