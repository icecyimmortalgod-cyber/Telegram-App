package com.example.telegramstorage.data

/**
 * Constants for the Private channel. The title is neutral and deliberately different from the Vault
 * channel's ("TG Storage - Data"): the Vault code finds its channel by title after a reinstall, and a
 * shared title would make it adopt this channel.
 */
internal object PrivateChannel {
    const val TITLE = "TG Storage - Sync"
    const val DESCRIPTION = ""
    const val PREFS_KEY = "PRIVATE_CHANNEL"
    const val ARCHIVED_KEY = "private_channel_archived"

    fun isPrivateChannelTitle(title: String?): Boolean = title == TITLE
}
