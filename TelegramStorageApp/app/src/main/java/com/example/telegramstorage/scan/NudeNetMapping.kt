package com.example.telegramstorage.scan

object NudeNetMapping {
    const val VERSION = 1
    const val INPUT = 320
    const val ANCHORS = 2100

    val CLASSES = listOf(
        "FEMALE_GENITALIA_COVERED", "FACE_FEMALE", "BUTTOCKS_EXPOSED", "FEMALE_BREAST_EXPOSED",
        "FEMALE_GENITALIA_EXPOSED", "MALE_BREAST_EXPOSED", "ANUS_EXPOSED", "FEET_EXPOSED",
        "BELLY_COVERED", "FEET_COVERED", "ARMPITS_COVERED", "ARMPITS_EXPOSED", "FACE_MALE",
        "BELLY_EXPOSED", "MALE_GENITALIA_EXPOSED", "ANUS_COVERED", "FEMALE_BREAST_COVERED",
        "BUTTOCKS_COVERED",
    )

    class Rule(val detectorClass: String, val code: String, val threshold: Float)

    val RULES = listOf(
        Rule("FEMALE_BREAST_EXPOSED", "anatomy:tits", 0.5f),
        Rule("BUTTOCKS_EXPOSED", "anatomy:ass", 0.5f),
    )

    fun bestScores(output: FloatArray, anchors: Int = ANCHORS, classes: Int = CLASSES.size): FloatArray {
        val best = FloatArray(classes)
        for (c in 0 until classes) {
            val base = (4 + c) * anchors
            var m = 0f
            for (a in 0 until anchors) {
                val v = output[base + a]
                if (v > m) m = v
            }
            best[c] = m
        }
        return best
    }

    fun codesFor(best: FloatArray): Set<String> =
        RULES.filter { r ->
            val i = CLASSES.indexOf(r.detectorClass)
            i >= 0 && best[i] >= r.threshold
        }.map { it.code }.toSet()

    fun topScoreFor(best: FloatArray, codes: Set<String>): Float =
        RULES.filter { it.code in codes }.maxOfOrNull { best[CLASSES.indexOf(it.detectorClass)] } ?: 0f

    fun combine(perFrame: List<Set<String>>, minHits: Int = FrameScan.MIN_HITS): Set<String> {
        if (perFrame.isEmpty()) return emptySet()
        val need = minOf(minHits, perFrame.size)
        return perFrame.flatten().toSet().filter { code -> perFrame.count { code in it } >= need }.toSet()
    }
}
