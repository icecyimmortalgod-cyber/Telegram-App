package com.example.telegramstorage.vault.keys

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

/** The stored header is unreadable (wrong magic or version, truncated, absurd lengths). */
internal class HeaderFormatException(message: String) : IOException(message)

/**
 * Everything the key layer stores on disk. NOTHING in it reveals a key or the recovery code: it holds
 * only salts, KDF parameters, and the vault key wrapped three ways (passphrase + device secret,
 * recovery code, biometric Keystore key), plus three status flags.
 *
 * KDF parameters and salt are bound into the passphrase wrap as associated data, so weakening them
 * on disk causes AEAD authentication to fail.
 *
 * Supported versions:
 * - Version 1 (PBKDF2-HMAC-SHA256):
 *   "VKH1" | u8(1) | flags u8 | iterations i32 | salt | wrapPassphrase | recoverySalt | wrapRecovery | wrapBiometric
 * - Version 2 (Argon2id v1.3, m_cost >= 65536 KiB, t_cost >= 3, p_cost >= 4):
 *   "VKH1" | u8(2) | flags u8 | mCostKib i32 | tCost i32 | pCost i32 | salt | wrapPassphrase | recoverySalt | wrapRecovery | wrapBiometric
 */
internal class VaultKeyHeader(
    val flags: Int,
    val iterations: Int,
    val salt: ByteArray,
    val wrapPassphrase: ByteArray,
    val recoverySalt: ByteArray,
    val wrapRecovery: ByteArray,
    val wrapBiometric: ByteArray,
    val version: Int = VERSION_PBKDF2,
    val argon2MemoryKib: Int = VaultKeyConfig.ARGON2_M_COST_KIB,
    val argon2TimeCost: Int = VaultKeyConfig.ARGON2_T_COST,
    val argon2Parallelism: Int = VaultKeyConfig.ARGON2_P_COST,
) {
    val panicked: Boolean get() = flags and FLAG_PANICKED != 0
    val deviceSecretWiped: Boolean get() = flags and FLAG_DEVICE_SECRET_WIPED != 0
    val biometricRevoked: Boolean get() = flags and FLAG_BIOMETRIC_REVOKED != 0
    val usesArgon2id: Boolean get() = version == VERSION_ARGON2ID

    fun copy(
        flags: Int = this.flags,
        iterations: Int = this.iterations,
        salt: ByteArray = this.salt,
        wrapPassphrase: ByteArray = this.wrapPassphrase,
        wrapBiometric: ByteArray = this.wrapBiometric,
        version: Int = this.version,
        argon2MemoryKib: Int = this.argon2MemoryKib,
        argon2TimeCost: Int = this.argon2TimeCost,
        argon2Parallelism: Int = this.argon2Parallelism,
    ) = VaultKeyHeader(
        flags = flags,
        iterations = iterations,
        salt = salt,
        wrapPassphrase = wrapPassphrase,
        recoverySalt = recoverySalt,
        wrapRecovery = wrapRecovery,
        wrapBiometric = wrapBiometric,
        version = version,
        argon2MemoryKib = argon2MemoryKib,
        argon2TimeCost = argon2TimeCost,
        argon2Parallelism = argon2Parallelism,
    )

    fun aadPassphrase(): ByteArray = if (usesArgon2id) {
        aadPassphraseArgon2id(argon2MemoryKib, argon2TimeCost, argon2Parallelism, salt)
    } else {
        aadPassphrase(iterations, salt)
    }

    fun aadRecovery(): ByteArray = aadRecovery(recoverySalt)

    fun encode(): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.write(MAGIC)
            out.writeByte(version)
            out.writeByte(flags)
            if (version == VERSION_ARGON2ID) {
                out.writeInt(argon2MemoryKib)
                out.writeInt(argon2TimeCost)
                out.writeInt(argon2Parallelism)
            } else {
                out.writeInt(iterations)
            }
            writeShort8(out, salt)
            writeShort16(out, wrapPassphrase)
            writeShort8(out, recoverySalt)
            writeShort16(out, wrapRecovery)
            writeShort16(out, wrapBiometric)
        }
        return bytes.toByteArray()
    }

    companion object {
        const val FLAG_PANICKED = 1
        const val FLAG_DEVICE_SECRET_WIPED = 2
        const val FLAG_BIOMETRIC_REVOKED = 4

        const val VERSION_PBKDF2 = 1
        const val VERSION_ARGON2ID = 2

        private val MAGIC = byteArrayOf('V'.code.toByte(), 'K'.code.toByte(), 'H'.code.toByte(), '1'.code.toByte())
        private const val MAX_ITERATIONS = 5_000_000
        private const val MAX_ARGON2_MEMORY_KIB = 1_048_576 // 1 GiB ceiling
        private const val MAX_ARGON2_TIME = 64
        private const val MAX_ARGON2_PARALLELISM = 64
        private const val MAX_WRAP = 4096

        fun aadPassphrase(iterations: Int, salt: ByteArray): ByteArray = KeyBytes.concat(
            VaultKeyConfig.LABEL_AAD_PASSPHRASE.toByteArray(Charsets.UTF_8),
            KeyBytes.intToBytes(iterations),
            salt,
        )

        fun aadPassphraseArgon2id(mCostKib: Int, tCost: Int, pCost: Int, salt: ByteArray): ByteArray = KeyBytes.concat(
            VaultKeyConfig.LABEL_AAD_PASSPHRASE_ARGON2.toByteArray(Charsets.UTF_8),
            KeyBytes.intToBytes(mCostKib),
            KeyBytes.intToBytes(tCost),
            KeyBytes.intToBytes(pCost),
            salt,
        )

        fun aadRecovery(recoverySalt: ByteArray): ByteArray = KeyBytes.concat(
            VaultKeyConfig.LABEL_AAD_RECOVERY.toByteArray(Charsets.UTF_8),
            recoverySalt,
        )

        /** Throws [HeaderFormatException] for anything that is not a well-formed v1 or v2 header. */
        fun decode(bytes: ByteArray): VaultKeyHeader {
            try {
                val input = DataInputStream(ByteArrayInputStream(bytes))
                val magic = ByteArray(MAGIC.size)
                input.readFully(magic)
                if (!magic.contentEquals(MAGIC)) throw HeaderFormatException("Bad magic")
                val version = input.readUnsignedByte()
                if (version != VERSION_PBKDF2 && version != VERSION_ARGON2ID) {
                    throw HeaderFormatException("Unsupported version $version")
                }
                val flags = input.readUnsignedByte()
                val iterations: Int
                val mCostKib: Int
                val tCost: Int
                val pCost: Int
                if (version == VERSION_ARGON2ID) {
                    mCostKib = input.readInt()
                    tCost = input.readInt()
                    pCost = input.readInt()
                    if (mCostKib < VaultKeyConfig.ARGON2_M_COST_KIB || mCostKib > MAX_ARGON2_MEMORY_KIB) {
                        throw HeaderFormatException("Bad Argon2id memory cost")
                    }
                    if (tCost < VaultKeyConfig.ARGON2_T_COST || tCost > MAX_ARGON2_TIME) {
                        throw HeaderFormatException("Bad Argon2id time cost")
                    }
                    if (pCost < VaultKeyConfig.ARGON2_P_COST || pCost > MAX_ARGON2_PARALLELISM) {
                        throw HeaderFormatException("Bad Argon2id parallelism")
                    }
                    iterations = VaultKeyConfig.PBKDF2_ITERATIONS
                } else {
                    iterations = input.readInt()
                    if (iterations < 1 || iterations > MAX_ITERATIONS) throw HeaderFormatException("Bad iteration count")
                    mCostKib = VaultKeyConfig.ARGON2_M_COST_KIB
                    tCost = VaultKeyConfig.ARGON2_T_COST
                    pCost = VaultKeyConfig.ARGON2_P_COST
                }
                val salt = readShort8(input)
                val wrapPassphrase = readShort16(input)
                val recoverySalt = readShort8(input)
                val wrapRecovery = readShort16(input)
                val wrapBiometric = readShort16(input)
                if (input.available() != 0) throw HeaderFormatException("Trailing bytes")
                if (salt.isEmpty() || recoverySalt.isEmpty() || wrapPassphrase.isEmpty() || wrapRecovery.isEmpty()) {
                    throw HeaderFormatException("Missing field")
                }
                if (version == VERSION_ARGON2ID && salt.size < VaultKeyConfig.ARGON2_MIN_SALT_BYTES) {
                    throw HeaderFormatException("Argon2id salt too short")
                }
                return VaultKeyHeader(
                    flags = flags,
                    iterations = iterations,
                    salt = salt,
                    wrapPassphrase = wrapPassphrase,
                    recoverySalt = recoverySalt,
                    wrapRecovery = wrapRecovery,
                    wrapBiometric = wrapBiometric,
                    version = version,
                    argon2MemoryKib = mCostKib,
                    argon2TimeCost = tCost,
                    argon2Parallelism = pCost,
                )
            } catch (e: HeaderFormatException) {
                throw e
            } catch (e: IOException) {
                throw HeaderFormatException("Truncated header")
            }
        }

        private fun writeShort8(out: DataOutputStream, data: ByteArray) {
            require(data.size <= 255)
            out.writeByte(data.size)
            out.write(data)
        }

        private fun writeShort16(out: DataOutputStream, data: ByteArray) {
            require(data.size <= MAX_WRAP)
            out.writeShort(data.size)
            out.write(data)
        }

        private fun readShort8(input: DataInputStream): ByteArray {
            val len = input.readUnsignedByte()
            if (len > input.available()) throw HeaderFormatException("Field longer than data")
            return ByteArray(len).also { input.readFully(it) }
        }

        private fun readShort16(input: DataInputStream): ByteArray {
            val len = input.readUnsignedShort()
            if (len > MAX_WRAP || len > input.available()) throw HeaderFormatException("Field longer than data")
            return ByteArray(len).also { input.readFully(it) }
        }
    }
}
