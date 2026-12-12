package com.example.telegramstorage.data

import java.io.File
import java.io.IOException

/** Safe, collision-free file names for anything written to disk. */
object FileNames {
    private const val MAX_CHARS = 120
    private const val MAX_UTF8_BYTES = 200
    // Path separators, Windows-reserved chars, ASCII C0/C1 controls, zero-width & BiDi override chars.
    private val UNSAFE = Regex("[\\\\/:*?\"<>|\\u0000-\\u001f\\u007f-\\u009f\\u200b-\\u200f\\u202a-\\u202e\\u2066-\\u2069]+")

    /**
     * Turns any name into one that is safe to use as a single path segment:
     * path separators, control/BiDi spoofing characters and ".." are replaced, leading dots
     * (hidden files) and trailing dots/spaces are trimmed, and the length is capped by both
     * character count and UTF-8 byte length (on code-point boundaries) while keeping the extension.
     * Never returns an empty string.
     */
    fun sanitize(name: String?): String {
        var s = (name ?: "").replace(UNSAFE, "_")
        while (s.contains("..")) s = s.replace("..", "_")
        s = s.trim().trimStart('.').trimEnd('.', ' ')
        if (s.isEmpty() || s.all { it == '_' }) return "file"

        if (s.length > MAX_CHARS || s.toByteArray(Charsets.UTF_8).size > MAX_UTF8_BYTES) {
            val dotIndex = s.lastIndexOf('.')
            val rawExt = if (dotIndex > 0 && dotIndex < s.length - 1) s.substring(dotIndex + 1) else ""
            val ext = truncateCodePoints(rawExt, maxChars = 10, maxBytes = 20)
            val base = if (ext.isNotEmpty()) s.substring(0, dotIndex) else s
            s = if (ext.isNotEmpty()) {
                val extBytes = ext.toByteArray(Charsets.UTF_8).size + 1 // '.' + ext
                val trimmedBase = truncateCodePoints(
                    base,
                    maxChars = (MAX_CHARS - ext.length - 1).coerceAtLeast(1),
                    maxBytes = (MAX_UTF8_BYTES - extBytes).coerceAtLeast(1),
                ).trimEnd('.', ' ')
                if (trimmedBase.isEmpty()) "file.$ext" else "$trimmedBase.$ext"
            } else {
                truncateCodePoints(s, maxChars = MAX_CHARS, maxBytes = MAX_UTF8_BYTES).trimEnd('.', ' ')
            }
        }
        return if (s.isEmpty() || s.all { it == '_' }) "file" else s
    }

    /** Truncate [input] on full Unicode code-point boundaries to fit within [maxChars] and [maxBytes] UTF-8. */
    private fun truncateCodePoints(input: String, maxChars: Int, maxBytes: Int): String {
        val out = StringBuilder()
        var bytes = 0
        var i = 0
        while (i < input.length) {
            val cp = input.codePointAt(i)
            val charCount = Character.charCount(cp)
            val cpBytes = when {
                cp <= 0x7F -> 1
                cp <= 0x7FF -> 2
                cp <= 0xFFFF -> 3
                else -> 4
            }
            if (out.length + charCount > maxChars || bytes + cpBytes > maxBytes) break
            out.appendCodePoint(cp)
            bytes += cpBytes
            i += charCount
        }
        return out.toString()
    }

    /**
     * Creates a new, empty file in [dir] named [name], or "name (1).ext", "name (2).ext"...
     * if that name is taken. Creation is atomic, so two downloads can never get the same file.
     */
    fun createUnique(dir: File, name: String): File {
        val safe = sanitize(name)
        val ext = safe.substringAfterLast('.', "")
        val base = if (ext.isEmpty()) safe else safe.substringBeforeLast('.')
        var n = 0
        while (n < 10_000) {
            val candidate = File(dir, if (n == 0) safe else if (ext.isEmpty()) "$base ($n)" else "$base ($n).$ext")
            if (candidate.createNewFile()) return candidate
            n++
        }
        throw IOException("Could not find a free file name for $safe")
    }
}
