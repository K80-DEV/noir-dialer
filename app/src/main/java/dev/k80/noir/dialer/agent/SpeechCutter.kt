package dev.k80.noir.dialer.agent

import kotlin.math.log10

/**
 * Cuts the caller's sound into sentences. It learns how loud the line is when nobody speaks, because every line has its own noise.
 * Sound is 16-bit mono with [RATE] samples a second and comes in parts of [PART] bytes.
 */
class SpeechCutter(endMillis: Int = END_MILLIS) {
    private val end = endMillis / MILLIS
    private var floor = -60.0
    private var known = false
    private var loud = 0
    private var quiet = 0
    private var spoken = 0
    private val before = ArrayDeque<ByteArray>()
    private val now = ArrayList<ByteArray>()

    /** Whether the caller is in the middle of a sentence. */
    val speaking get() = now.isNotEmpty()

    /** How long this sentence has been going on, without its pauses. */
    val spokenMillis get() = if (speaking) spoken * MILLIS else 0

    /** Answers the whole sentence once it is over. */
    fun add(part: ByteArray): ByteArray? {
        val level = level(part)
        if (!known) { known = true; floor = level.coerceIn(-70.0, -45.0) }
        // Falls quickly to a quieter line and rises slowly, or a long sentence would count as noise.
        floor += (level - floor) * if (level < floor) 0.2 else if (speaking) 0.0005 else 0.01
        val voice = level > floor + 9 && level > -48
        if (!speaking) {
            before.addLast(part)
            if (before.size > BEFORE) before.removeFirst()
            loud = if (voice) loud + 1 else (loud - 1).coerceAtLeast(0)
            if (loud >= START) { now += before; before.clear(); spoken = loud; quiet = 0; loud = 0 }
            return null
        }
        now += part
        if (voice) { spoken++; quiet = 0 } else quiet++
        if (quiet < end && now.size < MOST) return null
        val whole = spoken >= LEAST
        val sentence = ByteArray(now.sumOf { it.size })
        var place = 0
        for (piece in now) { piece.copyInto(sentence, place); place += piece.size }
        now.clear()
        quiet = 0
        // A cough or a click is not worth a question to the model.
        return sentence.takeIf { whole }
    }

    companion object {
        const val RATE = 16_000
        const val MILLIS = 20
        const val PART = RATE / 1000 * MILLIS * 2
        private const val BEFORE = 15
        private const val START = 4
        private const val LEAST = 10
        /** Enough to cut a recording into parts. */
        private const val END_MILLIS = 700
        /** In a conversation: people stop to think in the middle of a sentence, and nobody should cut them off. */
        const val TALK_END_MILLIS = 1_300
        private const val MOST = 25_000 / MILLIS

        fun level(part: ByteArray): Double {
            var sum = 0.0
            for (i in 0 until part.size / 2) { val it = ((part[2 * i].toInt() and 0xFF) or (part[2 * i + 1].toInt() shl 8)).toDouble(); sum += it * it }
            return if (part.size < 2 || sum == 0.0) -96.0 else 10 * log10(sum / (part.size / 2) / (32768.0 * 32768.0))
        }
    }
}
