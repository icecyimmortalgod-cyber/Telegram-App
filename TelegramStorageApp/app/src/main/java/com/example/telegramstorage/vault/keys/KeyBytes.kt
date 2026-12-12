package com.example.telegramstorage.vault.keys

import java.nio.CharBuffer
import java.text.Normalizer

/** Small helpers for handling secret bytes. Pure Kotlin, no android.* types. */
internal object KeyBytes {

    /**
     * UTF-8 bytes of [chars] after NFKC normalization (with a zero-allocation fast path when
     * [chars] is already normalized). The caller owns the returned array and must wipe it.
     */
    fun utf8(chars: CharArray): ByteArray {
        val raw = CharBuffer.wrap(chars)
        val input: CharBuffer = if (Normalizer.isNormalized(raw, Normalizer.Form.NFKC)) {
            raw
        } else {
            CharBuffer.wrap(Normalizer.normalize(raw, Normalizer.Form.NFKC))
        }
        val encoded = Charsets.UTF_8.encode(input)
        val out = ByteArray(encoded.remaining())
        encoded.get(out)
        if (encoded.hasArray()) encoded.array().fill(0)
        return out
    }

    fun wipe(vararg arrays: ByteArray?) {
        for (a in arrays) a?.fill(0)
    }

    fun concat(vararg parts: ByteArray): ByteArray {
        val out = ByteArray(parts.sumOf { it.size })
        var pos = 0
        for (p in parts) {
            System.arraycopy(p, 0, out, pos, p.size)
            pos += p.size
        }
        return out
    }

    fun intToBytes(value: Int): ByteArray = byteArrayOf(
        (value ushr 24).toByte(),
        (value ushr 16).toByte(),
        (value ushr 8).toByte(),
        value.toByte(),
    )
}
