package com.example.telegramstorage.ui.widget

/**
 * Works out which characters of a text change between two values and which way they should roll.
 * Pure logic (no Android classes) so it is unit tested on the JVM; [RollingNumberTextView] draws the result.
 */
object RollingDiff {

    /** Which way the digits travel: DOWN while the number is falling (a countdown), UP while it is rising. */
    enum class Travel { UP, DOWN }

    /** One character of the NEW text that rolls. [from] is the old character there, or null when the new text is longer. */
    data class Change(val index: Int, val from: Char?, val to: Char)

    data class Result(val changes: List<Change>, val travel: Travel)

    /**
     * Compares [old] and [new] from the END (so "9 s" -> "10 s" lines the digits up) and returns the digits that
     * changed. Returns null when the text should simply switch with no roll: either text empty, nothing changed,
     * or anything other than a digit changed (a label such as "1 min" -> "59 s").
     * [countdown] forces the digits to roll downward whatever the numbers do, like SwiftUI's numericText(countdown: true).
     */
    fun diff(old: String, new: String, countdown: Boolean = false): Result? {
        if (old.isEmpty() || new.isEmpty() || old == new) return null

        // Characters that disappear at the front must be digits too ("10 s" -> "9 s").
        for (i in 0 until (old.length - new.length)) if (!old[i].isDigit()) return null

        val changes = ArrayList<Change>()
        for (k in 0 until new.length) {
            val ni = new.length - 1 - k
            val oi = old.length - 1 - k
            val to = new[ni]
            val from = if (oi >= 0) old[oi] else null
            if (from == to) continue
            if (!to.isDigit()) return null
            if (from != null && !from.isDigit()) return null
            changes += Change(ni, from, to)
        }
        if (changes.isEmpty()) return null
        changes.reverse() // left to right

        val travel = when {
            countdown -> Travel.DOWN
            else -> {
                val before = firstNumber(old)
                val after = firstNumber(new)
                if (before != null && after != null && after < before) Travel.DOWN else Travel.UP
            }
        }
        return Result(changes, travel)
    }

    /** The first run of digits in [s] as a number, or null when there is none (or it is absurdly long). */
    fun firstNumber(s: String): Long? {
        var value = 0L
        var digits = 0
        for (ch in s) {
            val d = Character.digit(ch, 10)
            if (d >= 0) {
                if (++digits > 18) return null
                value = value * 10 + d
            } else if (digits > 0) {
                break
            }
        }
        return if (digits > 0) value else null
    }
}
