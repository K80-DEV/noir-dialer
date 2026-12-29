package dev.k80.noir.dialer.agent

import dev.k80.noir.dialer.link.SoundFile
import dev.k80.noir.dialer.link.mix

/** The voicemail: what the caller says sets the pace, and the agent's voice is laid over it at the moment it speaks. */
class AgentTape(private val file: SoundFile) {
    private val voice = ArrayDeque<ByteArray>()
    private var place = 0
    private var bytes = 0L
    private var open = true
    val millis @Synchronized get() = bytes * 1000 / (SpeechCutter.RATE * 2)

    @Synchronized
    fun caller(part: ByteArray) {
        if (!open) return
        val whole = part.copyOf()
        val over = ByteArray(whole.size)
        var filled = 0
        while (filled < over.size && voice.isNotEmpty()) {
            val first = voice.first()
            val count = minOf(first.size - place, over.size - filled)
            first.copyInto(over, filled, place, place + count)
            filled += count
            place += count
            if (place == first.size) { voice.removeFirst(); place = 0 }
        }
        if (filled > 0) mix(whole, over, whole.size)
        // A full disk ends the tape, never the call.
        if (runCatching { file.write(whole, whole.size) }.isFailure) close() else bytes += whole.size
    }

    @Synchronized
    fun agent(part: ByteArray) { if (open && part.isNotEmpty()) voice += part }

    /** The caller interrupted, so the rest was never heard. */
    @Synchronized
    fun hush() { voice.clear(); place = 0 }

    @Synchronized
    fun close() {
        if (!open) return
        open = false
        runCatching { file.close() }
    }

    companion object {
        /** Brings 16-bit mono sound to the rate of the tape. */
        fun convert(sound: ByteArray, from: Int): ByteArray {
            val to = SpeechCutter.RATE
            if (from == to) return sound
            val count = sound.size / 2
            fun at(i: Int) = i.coerceAtMost(count - 1).let { (sound[2 * it].toInt() and 0xFF) or (sound[2 * it + 1].toInt() shl 8) }
            return ByteArray((count.toLong() * to / from).toInt() * 2).also { made ->
                for (i in 0 until made.size / 2) {
                    val spot = i.toDouble() * from / to
                    val left = spot.toInt()
                    val value = (at(left) + (at(left + 1) - at(left)) * (spot - left)).toInt()
                    made[2 * i] = value.toByte()
                    made[2 * i + 1] = (value shr 8).toByte()
                }
            }
        }
    }
}
