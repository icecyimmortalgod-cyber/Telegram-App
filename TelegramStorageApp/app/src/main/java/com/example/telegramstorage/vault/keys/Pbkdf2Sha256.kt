package com.example.telegramstorage.vault.keys

import com.example.telegramstorage.vault.nativecore.NativeVaultCore

/**
 * Passphrase KDF facade delegating exclusively to the native Rust `libvault_crypto.so` engine.
 * Zero cryptographic primitives execute in Kotlin/Java.
 *
 * - New Vaults use memory-hard Argon2id (`deriveArgon2id`: `m_cost >= 65536` [64 MiB],
 *   `t_cost >= 3`, `p_cost >= 4`, >= 16-byte CSPRNG salt).
 * - Legacy v1 Vault headers use RFC 8018 PBKDF2-HMAC-SHA256 (`derive`) executed in Rust.
 */
internal object Pbkdf2Sha256 {
    private const val HLEN = 32

    /** The caller wipes [password]; all Rust KDF intermediates are zeroized on drop. */
    fun derive(password: ByteArray, salt: ByteArray, iterations: Int, dkLen: Int = HLEN): ByteArray {
        require(password.isNotEmpty()) { "Empty password" }
        require(iterations >= 1) { "Iterations must be at least 1" }
        require(dkLen in 1..HLEN * 255) { "Bad derived key length" }
        NativeVaultCore.requireLoaded()
        return NativeVaultCore.nativePbkdf2Sha256(password, salt, iterations, dkLen)
    }

    /** Memory-hard Argon2id v1.3 key derivation in native Rust (`m_cost >= 65536`, `t_cost >= 3`, `p_cost >= 4`). */
    fun deriveArgon2id(
        password: ByteArray,
        salt: ByteArray,
        mCostKib: Int = VaultKeyConfig.ARGON2_M_COST_KIB,
        tCost: Int = VaultKeyConfig.ARGON2_T_COST,
        pCost: Int = VaultKeyConfig.ARGON2_P_COST,
        dkLen: Int = HLEN,
    ): ByteArray {
        require(password.isNotEmpty()) { "Empty password" }
        require(salt.size >= VaultKeyConfig.ARGON2_MIN_SALT_BYTES) { "Argon2id salt must be at least 16 bytes" }
        require(mCostKib >= VaultKeyConfig.ARGON2_M_COST_KIB) { "Argon2id m_cost must be at least 65536 KiB" }
        require(tCost >= VaultKeyConfig.ARGON2_T_COST) { "Argon2id t_cost must be at least 3" }
        require(pCost >= VaultKeyConfig.ARGON2_P_COST) { "Argon2id p_cost must be at least 4" }
        NativeVaultCore.requireLoaded()
        return NativeVaultCore.nativeArgon2id(password, salt, mCostKib, tCost, pCost, dkLen)
    }
}
