package dev.k80.noir.dialer.helper

import kotlin.math.sqrt

/**
 * Self-check on a test call: first only the user speaks, then only the other side.
 * A recording that merely is not silent says nothing about whether both voices are in it.
 */
object VoiceCheck {
    enum class Result { BOTH, ONLY_YOU, ONLY_OTHER, SILENT }

    fun loudness(samples: ShortArray): Double =
        if (samples.isEmpty()) 0.0 else sqrt(samples.sumOf { it.toDouble() * it } / samples.size)

    /** The part of the time, in windows, in which something can be heard above the [quiet] part before. */
    private fun heard(samples: ShortArray, quiet: Double, window: Int): Boolean {
        val limit = maxOf(FLOOR, quiet * 3)
        val parts = samples.toList().chunked(window).filter { it.size == window }
        return parts.isNotEmpty() && parts.count { loudness(it.toShortArray()) > limit } >= maxOf(1, parts.size / 10)
    }

    fun check(quiet: ShortArray, you: ShortArray, other: ShortArray, rate: Int): Result {
        val still = loudness(quiet)
        val window = rate / 50
        val first = heard(you, still, window)
        val second = heard(other, still, window)
        return when {
            first && second -> Result.BOTH
            first -> Result.ONLY_YOU
            second -> Result.ONLY_OTHER
            else -> Result.SILENT
        }
    }

    private const val FLOOR = 60.0
}
