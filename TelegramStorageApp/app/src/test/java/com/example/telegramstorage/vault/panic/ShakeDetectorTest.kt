package com.example.telegramstorage.vault.panic

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ShakeDetectorTest {
    private val g = ShakeDetector.GRAVITY

    /** One sample whose total acceleration is [gForce] g. */
    private fun ShakeDetector.hit(gForce: Float, t: Long) = onSample(0f, 0f, gForce * g, t)

    /** Simulates one shake cycle: high spike followed by a return to rest so the next spike arms. */
    private fun ShakeDetector.pulse(gForce: Float, t: Long): Boolean {
        val fired = hit(gForce, t)
        if (!fired) hit(1.0f, t + 50L)
        return fired
    }

    @Test fun restingPhoneNeverTriggers() {
        val d = ShakeDetector()
        for (i in 0 until 1000) assertFalse(d.hit(1.0f, i * 20L))
    }

    @Test fun walkingStrengthNeverTriggers() {
        val d = ShakeDetector()
        for (i in 0 until 500) assertFalse(d.hit(2.0f, i * 200L))
    }

    @Test fun sustainedHighGWithoutDroppingBelowThresholdDoesNotTrigger() {
        val d = ShakeDetector()
        for (i in 0 until 20) assertFalse(d.hit(3.5f, 1_000L + i * 250L))
    }

    @Test fun fiveStrongSpikesInTheWindowTrigger() {
        val d = ShakeDetector()
        val results = (0 until 5).map { d.pulse(3.2f, 1_000L + it * 250L) }
        assertFalse(results.take(4).any { it })
        assertTrue(results[4])
    }

    @Test fun fourSpikesAreNotEnough() {
        val d = ShakeDetector()
        for (i in 0 until 4) assertFalse(d.pulse(3.5f, i * 250L))
    }

    @Test fun spikesSpreadOverTooLongNeverAdd() {
        val d = ShakeDetector(windowMs = 2_000L)
        for (i in 0 until 20) assertFalse(d.pulse(3.5f, i * 600L))
    }

    @Test fun spikesCloserThanMinGapCountOnce() {
        val d = ShakeDetector(minSpikeGapMs = 120L)
        // Alternating high/low every 10 ms over 400 ms: at most 4 spikes (0,120,240,360), so no trigger.
        for (i in 0 until 40) {
            val force = if (i % 2 == 0) 3.5f else 1.0f
            assertFalse(d.hit(force, i * 10L))
        }
    }

    @Test fun cooldownBlocksImmediateRetriggerThenItWorksAgain() {
        val d = ShakeDetector(cooldownMs = 3_000L)
        var t = 0L
        repeat(5) { d.pulse(3.5f, t); t += 250L }
        // Right after a shake, another full burst inside the cooldown does nothing.
        var again = false
        repeat(5) { again = again or d.pulse(3.5f, t); t += 250L }
        assertFalse(again)
        // After the cooldown a new burst triggers.
        t += 3_000L
        var third = false
        repeat(5) { third = third or d.pulse(3.5f, t); t += 250L }
        assertTrue(third)
    }

    @Test fun nanSamplesAreIgnored() {
        val d = ShakeDetector()
        assertFalse(d.onSample(Float.NaN, 0f, 50f, 0L))
        assertFalse(d.onSample(0f, Float.NaN, 50f, 300L))
    }

    @Test fun timestampGoingBackwardsResetsInsteadOfMisCounting() {
        val d = ShakeDetector()
        repeat(4) { d.pulse(3.5f, 10_000L + it * 250L) }
        // Clock jumps back: the old spikes must not count towards a shake.
        assertFalse(d.pulse(3.5f, 100L))
    }

    @Test fun resetForgetsPartialShake() {
        val d = ShakeDetector()
        repeat(4) { d.pulse(3.5f, it * 250L) }
        d.reset()
        assertFalse(d.pulse(3.5f, 1_100L))
    }

    @Test fun badSettingsAreRejected() {
        for (make in listOf<() -> Unit>(
            { ShakeDetector(thresholdG = 1f) },
            { ShakeDetector(spikesNeeded = 1) },
            { ShakeDetector(windowMs = 0L) },
        )) {
            try {
                make()
                fail("expected IllegalArgumentException")
            } catch (expected: IllegalArgumentException) {
            }
        }
    }
}
