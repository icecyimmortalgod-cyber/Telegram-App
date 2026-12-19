package com.example.telegramstorage.vault.offline

/**
 * Decides when "file not found" while deleting a `.vd` copy really means the copy is gone.
 *
 * On the phone's own storage providers a missing file is a missing file, so the copy counts as gone.
 * A cloud or network provider (Drive, OneDrive, a NAS app) can also report "not found" when it is
 * only offline or not synced yet. The copy may still exist there, so it stays on the list and the
 * next wipe tries again. Pure Kotlin so it can be unit tested.
 */
object OfflineWipeRules {
    private val LOCAL_AUTHORITIES = setOf(
        "com.android.externalstorage.documents",
        "com.android.providers.downloads.documents",
        "com.android.providers.media.documents",
    )

    fun missingMeansGone(authority: String?): Boolean = authority != null && authority in LOCAL_AUTHORITIES
}
