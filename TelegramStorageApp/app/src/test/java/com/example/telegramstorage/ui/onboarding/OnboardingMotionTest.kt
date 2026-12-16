package com.example.telegramstorage.ui.onboarding

import org.junit.Assert.assertEquals
import org.junit.Test

class OnboardingMotionTest {
    @Test
    fun pagesRestOnTheExpectedFrames() {
        assertEquals(0f, OnboardingMotion.framePosition(0f), 0f)
        assertEquals(71f, OnboardingMotion.framePosition(1f), 0f)
        assertEquals(126f, OnboardingMotion.framePosition(2f), 0.001f)
    }

    @Test
    fun blendingStaysInsideTheClip() {
        assertEquals(71, OnboardingMotion.nextFrame(1f))
        assertEquals(126, OnboardingMotion.nextFrame(2f))
    }

    @Test
    fun durationDependsOnThePagesCrossed() {
        assertEquals(1800L, OnboardingMotion.durationMs(0f, 1f))
        assertEquals(2100L, OnboardingMotion.durationMs(1f, 2f))
        assertEquals(4200L, OnboardingMotion.durationMs(2f, 0f))
        assertEquals(0L, OnboardingMotion.durationMs(1f, 1f))
    }

    @Test
    fun swipesSettleLikeTheDesign() {
        assertEquals(1, OnboardingMotion.settleTarget(0f, 0.2f, 60f))
        assertEquals(0, OnboardingMotion.settleTarget(1f, 0.8f, -60f))
        assertEquals(0, OnboardingMotion.settleTarget(0f, 0.05f, 20f))
        assertEquals(2, OnboardingMotion.settleTarget(2f, 2f, 200f))
        assertEquals(0, OnboardingMotion.settleTarget(0f, 0f, -200f))
    }
}
