package com.example.telegramstorage.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NudeNetMappingTest {

    private fun output(anchors: Int, set: Map<Pair<String, Int>, Float>): FloatArray {
        val out = FloatArray((4 + NudeNetMapping.CLASSES.size) * anchors)
        for ((k, v) in set) out[(4 + NudeNetMapping.CLASSES.indexOf(k.first)) * anchors + k.second] = v
        return out
    }

    @Test
    fun bestScoreIsMaxOverAnchors() {
        val out = output(3, mapOf(("BUTTOCKS_EXPOSED" to 0) to 0.2f, ("BUTTOCKS_EXPOSED" to 2) to 0.7f))
        val best = NudeNetMapping.bestScores(out, 3)
        assertEquals(0.7f, best[NudeNetMapping.CLASSES.indexOf("BUTTOCKS_EXPOSED")], 0f)
    }

    @Test
    fun thresholdDecidesCodes() {
        val out = output(2, mapOf(("FEMALE_BREAST_EXPOSED" to 1) to 0.6f, ("BUTTOCKS_EXPOSED" to 0) to 0.4f))
        val best = NudeNetMapping.bestScores(out, 2)
        assertEquals(setOf("anatomy:tits"), NudeNetMapping.codesFor(best))
        assertEquals(0.6f, NudeNetMapping.topScoreFor(best, setOf("anatomy:tits")), 0f)
    }

    @Test
    fun videoNeedsTwoFrames() {
        val frames = listOf(setOf("anatomy:ass"), emptySet(), setOf("anatomy:ass", "anatomy:tits"), emptySet(), emptySet())
        assertEquals(setOf("anatomy:ass"), NudeNetMapping.combine(frames))
        assertTrue(NudeNetMapping.combine(emptyList()).isEmpty())
        assertEquals(setOf("anatomy:tits"), NudeNetMapping.combine(listOf(setOf("anatomy:tits"))))
    }
}
