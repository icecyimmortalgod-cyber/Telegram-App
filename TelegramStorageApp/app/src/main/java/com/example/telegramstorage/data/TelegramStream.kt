package com.example.telegramstorage.data

import kotlinx.coroutines.runBlocking
import java.io.Closeable
import java.io.InterruptedIOException
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A Telegram file being played while it downloads (see [TelegramRepository.openVideoStream]).
 * [read] blocks the calling (player loader) thread until the requested bytes are on the phone.
 */
class TelegramStream internal constructor(
    private val tdFileId: Int,
    /** Total size of the file in bytes. */
    val size: Long,
    private val fetch: suspend (tdFileId: Int, position: Long, length: Int) -> ByteArray,
    private val onClose: suspend (tdFileId: Int) -> Unit,
) : Closeable {

    private val closed = AtomicBoolean(false)

    /**
     * Copies up to [length] bytes starting at [position] into [buffer] at [offset].
     * Returns the number of bytes copied, or -1 at the end of the file.
     */
    @Throws(IOException::class)
    fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (closed.get()) throw IOException("Stream closed")
        val wanted = TelegramStreamMath.wanted(position, length, size)
        if (wanted <= 0) return -1
        repeat(MAX_EMPTY_READS) {
            val bytes = try {
                runBlocking { fetch(tdFileId, position, wanted) }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("Streaming was stopped")
            } catch (e: IOException) {
                throw e
            } catch (e: Exception) {
                throw IOException(e.message ?: "Streaming failed", e)
            }
            if (bytes.isNotEmpty()) {
                val n = minOf(bytes.size, wanted)
                System.arraycopy(bytes, 0, buffer, offset, n)
                return n
            }
            if (closed.get()) throw IOException("Stream closed")
        }
        throw IOException("Telegram returned no data for this part of the video")
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) runBlocking { onClose(tdFileId) }
    }

    private companion object {
        const val MAX_EMPTY_READS = 5
    }
}

/** Pure byte-range arithmetic for [TelegramStream], unit tested. */
internal object TelegramStreamMath {
    /** How many bytes to ask for at [position]: never past the end, never more than [length]. */
    fun wanted(position: Long, length: Int, size: Long): Int {
        if (position < 0 || length <= 0 || position >= size) return 0
        return minOf(length.toLong(), size - position).toInt()
    }
}
