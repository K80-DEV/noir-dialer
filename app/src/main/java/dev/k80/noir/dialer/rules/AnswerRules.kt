package dev.k80.noir.dialer.rules

/** Which callers the agent speaks to before the phone rings. */
enum class Screens { NOBODY, SUSPECTS, UNKNOWN, ALL }

enum class Plan { RING, SCREEN, RING_THEN_AGENT }

data class AnswerSettings(
    val on: Boolean = false,
    val screens: Screens = Screens.NOBODY,
    /** The agent takes the call if nobody answers, before the carrier's voicemail does. */
    val voicemail: Boolean = false,
    /** SIM cards whose number belongs to the agent. Everything that comes there is for it. */
    val sims: List<String> = emptyList(),
)

object AnswerRules {
    /**
     * Decides how to handle a ringing call.
     * When [otherCall] is true and the user is speaking personally ([agentBusy] = false), the call rings normally.
     * When the agent itself is handling the other call ([agentBusy] = true), a screened call may be queued silently behind it.
     */
    fun plan(
        known: Boolean,
        suspect: Boolean,
        emergency: Boolean,
        otherCall: Boolean,
        sim: String,
        settings: AnswerSettings,
        agentBusy: Boolean = false,
        always: Boolean = false,
    ): Plan = when {
        // Help must always get through, and nobody should be put on hold when the user is already speaking personally.
        !settings.on || emergency || (otherCall && !agentBusy) -> Plan.RING
        // Who may always ring does not have to explain it to the agent first.
        always -> if (settings.voicemail) Plan.RING_THEN_AGENT else Plan.RING
        sim.isNotEmpty() && sim in settings.sims -> Plan.SCREEN
        settings.screens == Screens.ALL || settings.screens == Screens.UNKNOWN && !known || settings.screens == Screens.SUSPECTS && suspect && !known -> Plan.SCREEN
        settings.voicemail -> Plan.RING_THEN_AGENT
        else -> Plan.RING
    }

    /** True if [nowMinutes] falls inside [fromMinutes]..[untilMinutes], supporting overnight wrap-around. */
    fun quietActive(nowMinutes: Int, fromMinutes: Int, untilMinutes: Int): Boolean =
        if (fromMinutes == untilMinutes) false
        else if (fromMinutes < untilMinutes) nowMinutes in fromMinutes until untilMinutes
        else nowMinutes >= fromMinutes || nowMinutes < untilMinutes

    /** Whether this number rings even if the phone is on silent. Not if the carrier says that the number is [forged]. */
    fun always(number: String, numbers: List<String>, forged: Boolean): Boolean =
        !forged && Numbers.clean(number).isNotEmpty() && numbers.any { Numbers.relaxed(it, number) }
}

/** A part of the day in which the user is busy, in minutes since midnight. */
data class Busy(val from: Int, val until: Int)

object DayText {
    /** Free and busy times without a word about why. */
    fun day(name: String, busy: List<Busy>): String {
        val joined = ArrayList<Busy>()
        for (next in busy.filter { it.until > it.from }.sortedBy { it.from }) {
            val last = joined.lastOrNull()
            if (last != null && next.from <= last.until) joined[joined.size - 1] = Busy(last.from, maxOf(last.until, next.until)) else joined += next
        }
        return if (joined.isEmpty()) "$name: free" else "$name: busy " + joined.joinToString(", ") { "${clock(it.from)}-${clock(it.until)}" }
    }

    private fun clock(minutes: Int) = "%02d:%02d".format(java.util.Locale.ROOT, minutes / 60, minutes % 60)
}
