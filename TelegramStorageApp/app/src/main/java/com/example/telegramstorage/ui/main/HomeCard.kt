package com.example.telegramstorage.ui.main

import com.example.telegramstorage.data.DustSummary
import java.util.TimeZone

/**
 * The smart home card (cloud buddy + one line + one button): which state it shows and why.
 * Pure Kotlin with no Android types, so the rules are unit tested ([HomeCardTest]).
 */

/** Why the card is celebrating. */
sealed class Celebration {
    /** An upload run finished and [files] files were saved. */
    data class Uploaded(val files: Int) : Celebration()

    /** A cleanup (deleting files) ended and [bytes] were freed. */
    data class Freed(val bytes: Long) : Celebration()
}

/** Everything the card looks at. */
data class HomeCardInputs(
    /** Uploads that failed and wait for Retry or Dismiss. */
    val failedCount: Int,
    /** Uploads that are queued or running. */
    val activeCount: Int,
    /** False while the "Wi-Fi only" setting holds uploads back (see NetworkPolicy.canUpload). */
    val canUpload: Boolean,
    val dust: DustSummary,
    /** Whether today's dust nudge may be shown (see [DustNudgePolicy]). */
    val nudgeAllowed: Boolean,
    /** Set for a few seconds after an upload run or a cleanup ended. */
    val celebration: Celebration?,
)

/** The six faces of the buddy, in priority order (the first that applies wins). */
sealed class HomeCardState {
    /** An upload failed. Stays until the user retries or dismisses. */
    data class Worried(val failed: Int) : HomeCardState()

    /** Files are uploading right now. */
    data class Busy(val files: Int) : HomeCardState()

    /** Uploads are paused by the Wi-Fi-only setting. */
    object Sleepy : HomeCardState()

    /** Dusty files take up a large share. [months] is the dust time the user chose (6, 12 or 24). */
    data class Cluttered(val files: Int, val bytes: Long, val months: Int) : HomeCardState()

    /** An upload run or a cleanup just ended. */
    data class Celebrating(val reason: Celebration) : HomeCardState()

    /** Nothing needs attention. */
    object Happy : HomeCardState()
}

object HomeCardPolicy {
    /** Dust is "a large share" when it is at least this percent of everything stored ... */
    const val CLUTTER_MIN_SHARE_PERCENT = 25

    /** ... and at least this many bytes, so a small library is not nagged about a few small files. */
    const val CLUTTER_MIN_BYTES = 100L * 1024 * 1024

    /** How long the buddy celebrates. */
    const val CELEBRATION_MS = 4_000L

    fun isCluttered(dust: DustSummary): Boolean =
        dust.dustFiles > 0 &&
            dust.dustBytes >= CLUTTER_MIN_BYTES &&
            dust.dustBytes * 100 >= dust.totalBytes * CLUTTER_MIN_SHARE_PERCENT

    /** Picks the one thing to show: Worried > Busy > Sleepy > Cluttered > Celebrating > Happy. */
    fun resolve(i: HomeCardInputs, dustMonths: Int): HomeCardState = when {
        i.failedCount > 0 -> HomeCardState.Worried(i.failedCount)
        i.activeCount > 0 && i.canUpload -> HomeCardState.Busy(i.activeCount)
        i.activeCount > 0 -> HomeCardState.Sleepy
        i.nudgeAllowed && isCluttered(i.dust) -> HomeCardState.Cluttered(i.dust.dustFiles, i.dust.dustBytes, dustMonths)
        i.celebration != null -> HomeCardState.Celebrating(i.celebration)
        else -> HomeCardState.Happy
    }
}

/**
 * "At most once a day": the Cluttered card is offered on the first moment of a calendar day it applies,
 * stays up until the user dismisses it or taps Review, and is not offered again that day. The next day
 * it comes back if the dust is still there.
 */
object DustNudgePolicy {
    const val NEVER = -1L

    /** The local calendar day of [nowMillis], as days since 1970-01-01. */
    fun epochDay(nowMillis: Long, tz: TimeZone = TimeZone.getDefault()): Long =
        Math.floorDiv(nowMillis + tz.getOffset(nowMillis), 86_400_000L)

    /** [showingNow]: the nudge is on screen already (so it must not vanish just because it was marked as shown). */
    fun mayShow(today: Long, lastShownDay: Long, showingNow: Boolean): Boolean =
        showingNow || lastShownDay != today
}
