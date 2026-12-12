package com.example.telegramstorage.vault.keys

import java.io.IOException
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** In-memory header file. [failSaves] simulates a full disk. */
internal class MemoryHeaderStore : HeaderStore {
    var data: ByteArray? = null
    var failSaves = false

    override fun exists() = data != null
    override fun load(): ByteArray = data ?: throw IOException("missing")
    override fun save(bytes: ByteArray) {
        if (failSaves) throw IOException("disk full")
        data = bytes.copyOf()
    }

    override fun delete() {
        data = null
    }
}

/** A device secret that lives in memory. [onMac] lets a test act in the middle of a slow unlock. */
internal class TestDeviceSecret : DeviceSecret {
    private var key: ByteArray? = null
    var onMac: (() -> Unit)? = null

    override fun exists() = key != null
    override fun create() {
        key = ByteArray(32).also { SecureRandom().nextBytes(it) }
    }

    override fun mac(data: ByteArray): ByteArray {
        onMac?.invoke()
        val k = key ?: throw DeviceSecretMissingException()
        return Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(k, "HmacSHA256"))
            doFinal(data)
        }
    }

    override fun destroy() {
        key = null
    }
}

/** Pretends to be the Keystore biometric key: "wrapping" is a reversible XOR, which is fine for logic tests. */
internal class TestBiometricGateway : BiometricGateway {
    var enrolled = true
    var keyAlive = false
    var invalidated = false
    var createFails = false
    var deleteThrows = false

    override fun isStrongEnrolled() = enrolled
    override fun isKeyUsable() = keyAlive && !invalidated

    override fun createKeyAndWrap(secret: ByteArray): ByteArray {
        if (createFails) throw IllegalStateException("keystore refused")
        keyAlive = true
        invalidated = false
        return xor(secret)
    }

    override fun deleteKey() {
        if (deleteThrows) throw IllegalStateException("keystore refused")
        keyAlive = false
        invalidated = false
    }

    /** What the real prompt would return after a successful scan. */
    fun scan(wrapped: ByteArray): BiometricUnwrap = when {
        !keyAlive -> BiometricUnwrap.Unavailable
        invalidated -> BiometricUnwrap.KeyInvalidated
        else -> BiometricUnwrap.Success(xor(wrapped))
    }

    private fun xor(b: ByteArray) = ByteArray(b.size) { (b[it].toInt() xor 0x5A).toByte() }
}

internal fun containsBytes(haystack: ByteArray, needle: ByteArray): Boolean {
    if (needle.isEmpty() || needle.size > haystack.size) return false
    for (i in 0..haystack.size - needle.size) {
        var match = true
        for (j in needle.indices) {
            if (haystack[i + j] != needle[j]) {
                match = false
                break
            }
        }
        if (match) return true
    }
    return false
}
