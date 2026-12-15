package com.example.telegramstorage.ui.onboarding

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The timing rules of the onboarding, ported from the approved HTML design. `t` is the position in
 * pages: 0 is the first page, 2 the last, and values in between are mid-transition.
 */
internal object OnboardingMotion {
    const val PAGES = 3
    const val FRAME_COUNT = 127

    /** Frames 0..71 are the first transition (photos drop in), 72..126 the second (the lock). */
    private const val FIRST_CLIP_END = 71

    /** Fractional frame index for position [t]. */
    fun framePosition(t: Float): Float =
        if (t <= 1f) t * FIRST_CLIP_END
        else FIRST_CLIP_END + 1 + (t - 1f) * (FRAME_COUNT - FIRST_CLIP_END - 2)

    /** The frame blended on top of `framePosition(t)`; never crosses from one clip into the other. */
    fun nextFrame(t: Float): Int =
        min(framePosition(t).toInt() + 1, if (t <= 1f) FIRST_CLIP_END else FRAME_COUNT - 1)

    fun durationMs(from: Float, to: Float): Long {
        val perPage = if (max(from, to) > 1f) 2100f else 1800f
        return (perPage * abs(to - from)).toLong()
    }

    /** Where a released swipe settles. [dragDp] is positive when the finger moved left. */
    fun settleTarget(startT: Float, currentT: Float, dragDp: Float): Int {
        val page = when {
            dragDp > 40f -> floor(startT + 0.01f).toInt() + 1
            dragDp < -40f -> ceil(startT - 0.01f).toInt() - 1
            else -> currentT.roundToInt()
        }
        return page.coerceIn(0, PAGES - 1)
    }
}
