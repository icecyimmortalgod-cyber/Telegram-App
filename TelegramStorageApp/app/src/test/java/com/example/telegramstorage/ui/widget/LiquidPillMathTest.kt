package com.example.telegramstorage.ui.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidPillMathTest {

    @Test
    fun crossingAMilestoneReportsIt() {
        assertEquals(25, LiquidPillMath.milestoneCrossed(24, 25))
        assertEquals(50, LiquidPillMath.milestoneCrossed(40, 55))
        assertEquals(75, LiquidPillMath.milestoneCrossed(74, 100))
    }

    @Test
    fun jumpingOverSeveralReportsTheHighest() {
        assertEquals(75, LiquidPillMath.milestoneCrossed(10, 90))
    }

    @Test
    fun noMilestoneWhenNothingIsPassed() {
        assertNull(LiquidPillMath.milestoneCrossed(26, 49))
        assertNull(LiquidPillMath.milestoneCrossed(25, 25))
        assertNull(LiquidPillMath.milestoneCrossed(60, 30))
    }

    @Test
    fun anUnknownStartStaysQuiet() {
        assertNull(LiquidPillMath.milestoneCrossed(-1, 80))
    }

    @Test
    fun waveIsFlatAtTheEndsAndTallestInTheMiddle() {
        assertEquals(0f, LiquidPillMath.waveAmplitude(0f, 10f), 0.001f)
        assertEquals(0f, LiquidPillMath.waveAmplitude(1f, 10f), 0.001f)
        assertEquals(10f, LiquidPillMath.waveAmplitude(0.5f, 10f), 0.001f)
        assertTrue(LiquidPillMath.waveAmplitude(0.9f, 10f) < LiquidPillMath.waveAmplitude(0.5f, 10f))
    }

    @Test
    fun chaseSettlesOnTheTargetWithoutOvershoot() {
        var v = 0f
        repeat(40) { v = LiquidPillMath.chase(v, 0.6f, 16f) }
        assertEquals(0.6f, v, 0f)
        assertTrue(LiquidPillMath.chase(0f, 1f, 16f) in 0f..1f)
    }

    @Test
    fun chaseIsWithinTwoPercentAfterAboutTheMotionBudget() {
        var v = 0f
        var t = 0f
        while (t < 280f) { v = LiquidPillMath.chase(v, 1f, 16f); t += 16f }
        assertTrue("was $v", v > 0.97f)
    }

    @Test
    fun chaseFollowsAMovingTarget() {
        val v = LiquidPillMath.chase(0.9f, 0.3f, 16f)
        assertTrue(v < 0.9f && v > 0.3f)
    }
}
