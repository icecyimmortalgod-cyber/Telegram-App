package com.example.telegramstorage.ui.widget

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/** The plain maths behind [LiquidPillView], kept free of Android so it can be unit tested. */
object LiquidPillMath {

    /** Progress points that give a light tick while a single file uploads. */
    val MILESTONES = intArrayOf(25, 50, 75)

    /**
     * The highest milestone passed when progress moves up from [from] to [to] (both 0..100), or null.
     * An unknown start (-1) never counts, so a row that is drawn for the first time stays quiet.
     */
    fun milestoneCrossed(from: Int, to: Int): Int? {
        if (from < 0 || to <= from) return null
        return MILESTONES.lastOrNull { from < it && to >= it }
    }

    /**
     * How tall the wave on the leading edge is: full in the middle of the upload, flat at the very start and at
     * 100% so an empty or finished pill has a straight edge.
     */
    fun waveAmplitude(progress: Float, maxPx: Float): Float {
        val p = progress.coerceIn(0f, 1f)
        return maxPx * sqrt(sin(PI * p).toFloat().coerceAtLeast(0f))
    }

    /**
     * Moves [current] toward [target] like a settling spring: the gap shrinks by a constant fraction per time
     * step, so it is frame-rate independent and interruptible (a new target just changes the goal). With
     * [tauMs] = 70 it is within 2% of the target after about 270 ms, inside the app's 280 ms motion budget.
     */
    fun chase(current: Float, target: Float, dtMs: Float, tauMs: Float = 70f): Float {
        if (abs(target - current) < SNAP) return target
        val next = target + (current - target) * exp(-dtMs / tauMs)
        return if (abs(target - next) < SNAP) target else next
    }

    private const val SNAP = 0.002f
}
