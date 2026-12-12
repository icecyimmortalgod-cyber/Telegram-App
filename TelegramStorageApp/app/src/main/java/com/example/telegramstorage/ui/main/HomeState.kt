package com.example.telegramstorage.ui.main

import com.example.telegramstorage.data.CategoryUsage
import com.example.telegramstorage.data.DustSummary
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.TelegramFile

/** Everything the Home screen shows, in one value. "Dust" = old files not opened for N months. */
data class HomeState(
    val totalBytes: Long,
    val totalFiles: Int,
    val dustBytes: Long,
    val dustFiles: Int,
    /** Files per category; every category is present (0 when empty). */
    val counts: Map<FileCategory, Int>,
    val recent: List<TelegramFile>,
    /** Stored bytes per category, for the type bar. */
    val bytes: Map<FileCategory, Long> = emptyMap(),
) {
    /** Dust as a share of everything stored, 0f..1f, for the storage-card gauge. */
    val dustFraction: Float get() = gaugeFraction(dustBytes, totalBytes)

    companion object {
        val EMPTY = HomeState(0L, 0, 0L, 0, FileCategory.values().associateWith { 0 }, emptyList())

        /** dustBytes / totalBytes clamped to 0..1; 0 when there is nothing stored. */
        fun gaugeFraction(dustBytes: Long, totalBytes: Long): Float =
            if (totalBytes <= 0L) 0f else (dustBytes.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f)

        /** Combines the three sources. Total files is the sum of the per-category counts. */
        fun from(summary: DustSummary, usage: List<CategoryUsage>, recent: List<TelegramFile>): HomeState {
            val counts = FileCategory.values().associateWith { c -> usage.firstOrNull { it.category == c }?.fileCount ?: 0 }
            return HomeState(
                totalBytes = summary.totalBytes,
                totalFiles = counts.values.sum(),
                dustBytes = summary.dustBytes,
                dustFiles = summary.dustFiles,
                counts = counts,
                recent = recent,
                bytes = usage.associate { it.category to it.bytes.coerceAtLeast(0L) },
            )
        }
    }
}
