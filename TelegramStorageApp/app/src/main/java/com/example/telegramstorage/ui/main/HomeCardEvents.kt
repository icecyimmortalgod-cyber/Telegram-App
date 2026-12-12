package com.example.telegramstorage.ui.main

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Things that happened elsewhere (the upload worker, a cleanup) that make the home card celebrate.
 * Like [com.example.telegramstorage.upload.UploadTracker] this lives in the process, so it is only seen
 * while the home screen is open, which is when "just finished" means something.
 */
object HomeCardEvents {
    private val _celebrations = MutableSharedFlow<Celebration>(extraBufferCapacity = 8)
    val celebrations: SharedFlow<Celebration> = _celebrations.asSharedFlow()

    /** An upload run ended with [files] files saved. */
    fun uploaded(files: Int) {
        if (files > 0) _celebrations.tryEmit(Celebration.Uploaded(files))
    }

    /** A cleanup deleted files that took [bytes]. */
    fun freed(bytes: Long) {
        if (bytes > 0) _celebrations.tryEmit(Celebration.Freed(bytes))
    }
}
