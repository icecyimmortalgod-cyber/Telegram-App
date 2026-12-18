package com.example.telegramstorage.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameScanTest {
    @Test fun noScoresIsNeverPrivate() {
        assertFalse(FrameScan.isPrivate(emptyList()))
    }

    @Test fun needsTwoHitsWhenFiveFramesAreScored() {
        assertFalse(FrameScan.isPrivate(listOf(0.9f, 0.1f, 0.2f, 0.3f, 0.4f)))
        assertTrue(FrameScan.isPrivate(listOf(0.9f, 0.85f, 0.2f, 0.3f, 0.4f)))
    }

    @Test fun singleScoredFrameMustBeAHit() {
        assertTrue(FrameScan.isPrivate(listOf(0.95f)))
        assertFalse(FrameScan.isPrivate(listOf(0.5f)))
    }

    @Test fun thresholdIsInclusive() {
        assertTrue(FrameScan.isPrivate(listOf(0.8f, 0.8f), threshold = 0.8f))
    }

    @Test fun sampleTimesAreEvenlySpacedInsideTheVideo() {
        // 6 s video, 5 frames: at 1 s, 2 s, 3 s, 4 s, 5 s.
        assertEquals(listOf(1_000_000L, 2_000_000L, 3_000_000L, 4_000_000L, 5_000_000L), FrameScan.sampleTimesMicros(6_000L, 5))
    }

    @Test fun unknownDurationGivesNoSamples() {
        assertTrue(FrameScan.sampleTimesMicros(0L).isEmpty())
        assertTrue(FrameScan.sampleTimesMicros(-5L).isEmpty())
    }
}
