package com.example.telegramstorage.vault.panic

import kotlin.math.sqrt

/**
 * Pure-Kotlin shake detector (no android.* types). Feed it accelerometer samples; [onSample]
 * returns true on the sample that completes a deliberate shake.
 *
 * A "spike" is a rising-edge crossing to at least [thresholdG] (in g, gravity included): acceleration
 * must drop back below [thresholdG] before the next spike can be counted, so sustained high-G
 * vibration or spinning does not trigger false panics.
 *
 * Not thread-safe: call from one thread (the sensor callback).
 */
class ShakeDetector(
    private val thresholdG: Float = 2.8f,
    private val spikesNeeded: Int = 5,
    private val windowMs: Long = 2_000L,
    private val minSpikeGapMs: Long = 120L,
    private val cooldownMs: Long = 3_000L,
) {
    init {
        require(thresholdG > 1f) { "threshold must exceed gravity" }
        require(spikesNeeded >= 2) { "need at least 2 spikes" }
        require(windowMs > 0 && minSpikeGapMs >= 0 && cooldownMs >= 0)
    }

    private val spikeTimes = LongArray(spikesNeeded)
    private var count = 0
    private var lastSpikeAt = Long.MIN_VALUE
    private var ignoreUntil = Long.MIN_VALUE
    private var armed = true

    /** [x], [y], [z] in m/s^2 as the sensor reports them; [timestampMs] must be monotonic. */
    fun onSample(x: Float, y: Float, z: Float, timestampMs: Long): Boolean {
        if (x.isNaN() || y.isNaN() || z.isNaN()) return false
        if (timestampMs < ignoreUntil && ignoreUntil != Long.MIN_VALUE) {
            // Clock going backwards while in cooldown: do not stay stuck forever.
            if (ignoreUntil - timestampMs > cooldownMs) reset()
            return false
        }
        if (lastSpikeAt != Long.MIN_VALUE && timestampMs < lastSpikeAt) reset()

        val g = sqrt(x * x + y * y + z * z) / GRAVITY
        if (g < thresholdG) {
            armed = true
            return false
        }
        if (!armed) return false

        if (lastSpikeAt != Long.MIN_VALUE && timestampMs - lastSpikeAt < minSpikeGapMs) return false
        armed = false
        lastSpikeAt = timestampMs

        // Drop spikes that fell out of the window (oldest first).
        var kept = 0
        for (i in 0 until count) {
            if (timestampMs - spikeTimes[i] <= windowMs) spikeTimes[kept++] = spikeTimes[i]
        }
        count = kept

        if (count == spikesNeeded) {
            for (i in 1 until count) spikeTimes[i - 1] = spikeTimes[i]
            count--
        }
        spikeTimes[count++] = timestampMs

        if (count >= spikesNeeded) {
            reset()
            ignoreUntil = timestampMs + cooldownMs
            return true
        }
        return false
    }

    fun reset() {
        count = 0
        lastSpikeAt = Long.MIN_VALUE
        ignoreUntil = Long.MIN_VALUE
        armed = true
    }

    companion object {
        const val GRAVITY = 9.80665f
    }
}
