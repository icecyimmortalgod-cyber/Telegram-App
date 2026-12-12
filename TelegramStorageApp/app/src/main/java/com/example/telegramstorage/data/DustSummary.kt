package com.example.telegramstorage.data

/** What the dust query returns: dusty files (not kept), their bytes, and everything stored (see [TelegramFileDao.dustSummary]). */
data class DustSummary(val dustFiles: Int, val dustBytes: Long, val totalBytes: Long) {
    companion object {
        val NONE = DustSummary(0, 0L, 0L)
    }
}
