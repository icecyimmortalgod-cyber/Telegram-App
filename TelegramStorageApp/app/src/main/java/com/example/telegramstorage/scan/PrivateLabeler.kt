package com.example.telegramstorage.scan

import java.io.File

data class LabelResult(
    val labels: List<Label>,
    val score: Float,
    val durationMs: Long,
    val version: Int,
)

interface PrivateLabeler {
    suspend fun label(file: File, mime: String): LabelResult?
}
