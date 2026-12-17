package com.example.telegramstorage.ui.storage

import com.example.telegramstorage.data.CleanupResult

/**
 * Hands the newest Smart cleanup scan from the list screen to the review screen. It lives only in
 * memory: if the process was restarted the review screen simply closes and the list scans again.
 */
internal object CleanupSession {
    @Volatile
    var result: CleanupResult? = null
}
