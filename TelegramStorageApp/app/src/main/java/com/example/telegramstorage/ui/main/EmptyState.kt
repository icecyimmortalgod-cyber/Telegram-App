package com.example.telegramstorage.ui.main

/** Which message the category screen shows when its list is empty. */
internal enum class EmptyState {
    /** The category has no files at all: invite the user to upload one. */
    NO_FILES,

    /** A search is active and nothing matches it. */
    NO_MATCHES,
}

/**
 * The empty state for the current search box text. Any non-blank text means a search is active
 * (the same trimming the list query uses), so "Tap Upload to add your first file" is never shown
 * for a search that merely found nothing.
 */
internal fun emptyStateFor(query: String): EmptyState =
    if (query.isBlank()) EmptyState.NO_FILES else EmptyState.NO_MATCHES
