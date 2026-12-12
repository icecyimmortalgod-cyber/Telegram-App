package com.example.telegramstorage.release

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

data class RecoveryBundle(val wrappedKeyHeader: ByteArray, val sealedIndex: ByteArray)

/** Binary offline backup: wrapped key header + already-encrypted Vault index. No plaintext key or file bytes. */
object RecoveryBundleCodec {
    private val MAGIC = byteArrayOf(0x56, 0x52, 0x42, 0x31) // VRB1
    fun encode(header: ByteArray, index: ByteArray): ByteArray {
        require(header.size in 1..16_384 && index.size in 1..64 * 1024 * 1024)
        return ByteArrayOutputStream().also { bytes -> DataOutputStream(bytes).use { out ->
            out.write(MAGIC); out.writeInt(header.size); out.write(header); out.writeInt(index.size); out.write(index)
        } }.toByteArray()
    }
    fun decode(bytes: ByteArray): RecoveryBundle {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        val magic = ByteArray(4); input.readFully(magic)
        if (!magic.contentEquals(MAGIC)) throw IOException("Not a Vault recovery bundle")
        val h = input.readInt(); if (h !in 1..16_384 || h > input.available()) throw IOException("Invalid recovery header")
        val header = ByteArray(h); input.readFully(header)
        val n = input.readInt(); if (n !in 1..64 * 1024 * 1024 || n > input.available()) throw IOException("Invalid encrypted index")
        val index = ByteArray(n); input.readFully(index)
        if (input.available() != 0) throw IOException("Unexpected recovery data")
        return RecoveryBundle(header, index)
    }
}
