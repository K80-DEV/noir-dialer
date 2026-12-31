package dev.k80.noir.dialer.rules

enum class Suspicion { NEIGHBOUR, WAVE, UNKNOWN }

data class SuspectSettings(
    val neighbours: Boolean = false,
    val waves: Boolean = false,
    /** Every unknown caller is a suspect until they call a second time. */
    val twice: Boolean = false,
    val own: List<String> = emptyList(),
)

/** An earlier call. [talked] is true if both sides spoke or if the user called this number. */
data class Past(val number: String, val at: Long, val talked: Boolean, val known: Boolean)

/**
 * Finds callers who use a new number each time. They can be told by the pattern, never by the number.
 * It is a guess, so a second call soon after the first always gets through: machines go on to the next number, people try again.
 */
object Waves {
    private const val LAST = 4
    private const val DAY = 86_400_000L
    private const val AGAIN = 10 * 60_000L

    /** The number without its last four digits: a block of 10,000 lines. */
    private fun block(number: String): String? = Numbers.clean(number).takeIf { it.count(Char::isDigit) >= 9 }?.dropLast(LAST)

    fun suspicion(caller: Caller, past: List<Past>, settings: SuspectSettings, now: Long): Suspicion? {
        if (caller.contact || caller.unsure || caller.emergency || caller.emergencyCallback) return null
        val block = block(caller.number) ?: return null
        val same = past.filter { Numbers.relaxed(it.number, caller.number) }
        if (same.any { it.talked || it.known } || same.any { now - it.at in 0..AGAIN }) return null
        if (settings.waves) {
            val others = past.filter { now - it.at in 0..14 * DAY && block(it.number) == block }
            // Somebody the user talks to lives in this block, for example a hospital or a company.
            if (others.none { it.talked || it.known } && others.map { Numbers.clean(it.number) }.toSet().size >= 3) return Suspicion.WAVE
        }
        if (settings.neighbours && settings.own.any { own -> block(own)?.let { near(it, block) } == true }) return Suspicion.NEIGHBOUR
        return Suspicion.UNKNOWN.takeIf { settings.twice }
    }

    /** The user may have written the own number without the country. */
    private fun near(own: String, block: String) = own == block || !own.startsWith("+") && own.trimStart('0').let { it.length >= 5 && block.endsWith(it) }
}
