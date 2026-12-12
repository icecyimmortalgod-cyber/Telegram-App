package com.example.telegramstorage.vault.crypto

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/*
 * Small java.io stream helpers for RustVaultCrypto (zero crypto logic, zero third-party SDKs).
 */

/**
 * Forwards writes to [target] but never closes it: [close] only flushes.
 */
internal class NonClosingOutputStream(private val target: OutputStream) : OutputStream() {
    override fun write(b: Int) {
        target.write(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        target.write(b, off, len)
    }

    override fun flush() {
        target.flush()
    }

    override fun close() {
        target.flush()
    }
}

/**
 * Wraps the ciphertext source and remembers (a) how many bytes were read from it and (b) the last
 * [IOException] IT threw. That lets [RustVaultCrypto] distinguish genuine I/O failures from
 * authentication/tampering failures ([com.example.telegramstorage.vault.VaultTamperException]).
 */
internal class SourceTrackingInputStream(private val source: InputStream) : InputStream() {
    var bytesRead: Long = 0L
        private set

    var failure: IOException? = null
        private set

    override fun read(): Int {
        try {
            val value = source.read()
            if (value >= 0) bytesRead++
            return value
        } catch (e: IOException) {
            failure = e
            throw e
        }
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        try {
            val count = source.read(b, off, len)
            if (count > 0) bytesRead += count.toLong()
            return count
        } catch (e: IOException) {
            failure = e
            throw e
        }
    }

    override fun available(): Int = source.available()

    override fun close() {
        source.close()
    }
}
