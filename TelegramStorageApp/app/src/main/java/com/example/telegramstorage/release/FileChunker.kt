package com.example.telegramstorage.release

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale

/** Splits a local file into numbered binary parts. The caller must upload every part and retain the manifest. */
object FileChunker {
    const val DEFAULT_PART_BYTES = 1900L * 1024 * 1024
    data class Part(val index: Int, val file: File, val bytes: Long)

    fun split(source: File, destination: File, partBytes: Long = DEFAULT_PART_BYTES): List<Part> {
        require(source.isFile && partBytes > 0)
        if (!destination.exists() && !destination.mkdirs()) throw IOException("Cannot create split directory")
        val parts = mutableListOf<Part>()
        FileInputStream(source).use { input ->
            val buffer = ByteArray(1024 * 1024)
            try {
                var index = 0
                while (true) {
                    val part = File(destination, String.format(Locale.ROOT, "part-%05d.bin", index + 1))
                    var written = 0L
                    FileOutputStream(part).use { output ->
                        while (written < partBytes) {
                            val wanted = minOf(buffer.size.toLong(), partBytes - written).toInt()
                            val n = input.read(buffer, 0, wanted)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                            written += n
                        }
                    }
                    if (written == 0L) {
                        part.delete()
                        break
                    }
                    parts += Part(index + 1, part, written)
                    index++
                    if (written < partBytes) break
                }
            } finally {
                buffer.fill(0)
            }
        }
        return parts
    }

    /** Reassemble parts in numeric order via a temporary file + atomic rename; caller verifies hash against manifest. */
    fun join(parts: List<Part>, destination: File): Long {
        require(parts.isNotEmpty() && parts.map { it.index }.sorted() == (1..parts.size).toList())
        destination.parentFile?.let { if (!it.exists()) it.mkdirs() }
        val tmp = File(destination.parentFile, "${destination.name}.tmp")
        var total = 0L
        val buffer = ByteArray(1024 * 1024)
        try {
            FileOutputStream(tmp).use { output ->
                parts.sortedBy { it.index }.forEach { part ->
                    FileInputStream(part.file).use { input ->
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                            total += n
                        }
                    }
                }
                output.fd.sync()
            }
            if (!tmp.renameTo(destination)) {
                tmp.copyTo(destination, overwrite = true)
                tmp.delete()
            }
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        } finally {
            buffer.fill(0)
        }
        return total
    }
}
