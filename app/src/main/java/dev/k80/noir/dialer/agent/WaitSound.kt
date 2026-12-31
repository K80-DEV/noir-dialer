package dev.k80.noir.dialer.agent

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** What a caller hears if the agent takes long. All of these are computed here, none is a recording. */
enum class WaitSound {
    CHIME, PAGES, TYPING, BELL, DROPS, PULSE,
    /** A file that the user has chosen, see [OwnSound]. */
    OWN,
    WORDS, NOTHING;

    val isSound get() = this != WORDS && this != NOTHING

    /** 16-bit mono sound of [RATE] Hz. The notes lie where a telephone line carries them. */
    fun sound(): ByteArray = when (this) {
        CHIME -> bytes(1.0) { note(it, 0.0, 660.0, 0.5, 3.0) + note(it, 0.22, 880.0, 0.65, 3.0) }
        PULSE -> bytes(0.45) { note(it, 0.0, 440.0, 0.12, 1.0) + note(it, 0.24, 440.0, 0.12, 1.0) }
        BELL -> bytes(1.5) { note(it, 0.0, 784.0, 1.5, 5.0) + 0.45 * note(it, 0.0, 1568.0, 1.1, 6.0) + 0.2 * note(it, 0.0, 2352.0, 0.7, 7.0) }
        DROPS -> bytes(0.95) { drop(it, 0.0, 620.0) + 0.7 * drop(it, 0.31, 820.0) + 0.8 * drop(it, 0.7, 700.0) }
        PAGES -> pages()
        TYPING -> typing()
        else -> ByteArray(0)
    }

    private fun note(at: Double, from: Double, pitch: Double, seconds: Double, fall: Double): Double {
        val time = at - from
        // Soft at both ends, or it would click.
        if (time < 0 || time > seconds) return 0.0
        return sin(2 * PI * pitch * time) * min(1.0, time / 0.03) * min(1.0, (seconds - time) / 0.05) * exp(-fall * time / seconds)
    }

    /** The pitch goes up while the sound fades. */
    private fun drop(at: Double, from: Double, pitch: Double): Double {
        val time = at - from
        if (time < 0 || time > 0.2) return 0.0
        return sin(2 * PI * (pitch * time + 2_200 * time * time)) * min(1.0, time / 0.004) * min(1.0, (0.2 - time) / 0.03) * exp(-18 * time)
    }

    /** Paper: a rustle that swells while the page lifts, and a soft slap when it lies down. */
    private fun pages(): ByteArray {
        val noise = Noise(7, 500.0, 3_400.0)
        val low = Noise(11, 250.0, 900.0)
        val crackle = Random(3)
        var rough = 1.0
        var count = 0
        return bytes(0.85) { at ->
            // Paper does not hiss evenly.
            if (count++ % 90 == 0) rough = 0.35 + 0.65 * crackle.nextDouble()
            val lift = if (at < 0.5) sin(PI * at / 0.5).pow(2) else 0.0
            val slap = if (at < 0.5) 0.0 else min(1.0, (at - 0.5) / 0.006) * exp(-(at - 0.5) / 0.05)
            noise.next() * (lift * rough * 0.8 + slap * 0.6) + low.next() * slap * 1.2
        }
    }

    private fun typing(): ByteArray {
        val noise = Noise(5, 900.0, 3_400.0)
        val keys = doubleArrayOf(0.02, 0.15, 0.24, 0.41, 0.52, 0.68, 0.77, 1.02)
        return bytes(1.2) { at ->
            val hiss = noise.next()
            keys.withIndex().sumOf { (number, key) ->
                val time = at - key
                if (time < 0 || time > 0.06) 0.0
                else (hiss * exp(-time / 0.006) + 0.35 * sin(2 * PI * (330 + 25 * (number % 3)) * time) * exp(-time / 0.012)) * min(1.0, time / 0.001) * (0.7 + 0.3 * (number % 2))
            }
        }
    }

    /** Noise between two pitches. It is the same every time. */
    private class Noise(seed: Long, low: Double, high: Double) {
        private val random = Random(seed)
        private val up = 1 - exp(-2 * PI * high / RATE)
        private val down = 1 - exp(-2 * PI * low / RATE)
        private var soft = 0.0
        private var deep = 0.0
        fun next(): Double { soft += up * (random.nextGaussian() - soft); deep += down * (soft - deep); return soft - deep }
    }

    companion object {
        const val RATE = 16_000
        /** Quiet beside a voice. */
        private const val LOUD = 0.11
        fun of(name: String) = entries.firstOrNull { it.name == name } ?: CHIME

        private fun bytes(seconds: Double, wave: (Double) -> Double): ByteArray {
            val values = DoubleArray((seconds * RATE).toInt()) { wave(it.toDouble() / RATE) }
            return bytes(values, LOUD)
        }

        /** The loudest point is [loud], and neither end clicks. */
        internal fun bytes(values: DoubleArray, loud: Double): ByteArray {
            val most = values.maxOfOrNull { abs(it) } ?: 0.0
            val made = ByteArray(values.size * 2)
            if (most <= 0.0) return made
            for (i in values.indices) {
                val ends = min(1.0, min(i, values.size - 1 - i) / (RATE * 0.004))
                val value = (values[i] / most * loud * ends * Short.MAX_VALUE).toInt()
                made[2 * i] = value.toByte()
                made[2 * i + 1] = (value shr 8).toByte()
            }
            return made
        }
    }
}
