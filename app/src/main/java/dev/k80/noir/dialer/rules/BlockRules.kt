package dev.k80.noir.dialer.rules

import java.time.LocalDateTime

enum class Match { EXACT, RELAXED, STARTS, REGEX }

data class BlockEntry(val number: String, val match: Match = Match.RELAXED, val schedule: Schedule? = null) {
    fun fits(caller: String, time: LocalDateTime): Boolean = (schedule?.covers(time) ?: true) && when (match) {
        Match.EXACT -> Numbers.exact(number, caller)
        Match.RELAXED -> Numbers.relaxed(number, caller)
        Match.STARTS -> Numbers.clean(number).let { it.length >= 2 && Numbers.clean(caller).startsWith(it) }
        Match.REGEX -> matchesRegex(number, caller)
    }

    companion object {
        fun matchesRegex(pattern: String, caller: String): Boolean {
            if (pattern.isBlank() || caller.isBlank()) return false
            return runCatching {
                val regex = Regex(pattern)
                regex.containsMatchIn(caller) || regex.containsMatchIn(Numbers.clean(caller))
            }.getOrDefault(false)
        }
    }
}

enum class BlockReason { LISTED, HIDDEN, UNKNOWN, SPAM }

data class BlockSettings(
    val entries: List<BlockEntry> = emptyList(),
    val allowed: List<String> = emptyList(),
    val hidden: Boolean = false,
    val unknown: Boolean = false,
    val spam: Boolean = false,
)

data class Caller(val number: String, val contact: Boolean = false, val spam: Boolean = false, val emergency: Boolean = false, val emergencyCallback: Boolean = false,
    /** The contacts could not be asked, so this may be a friend. */
    val unsure: Boolean = false)

object BlockRules {
    /** Why this caller is refused, or null to let it ring. In doubt it rings. */
    fun reason(caller: Caller, settings: BlockSettings, time: LocalDateTime): BlockReason? {
        // Help must always get through, also when it calls back from a number nobody knows.
        if (caller.emergency || caller.emergencyCallback) return null
        if (Numbers.clean(caller.number).isEmpty()) return BlockReason.HIDDEN.takeIf { settings.hidden }
        if (settings.allowed.any { Numbers.relaxed(it, caller.number) }) return null
        if (settings.entries.any { it.fits(caller.number, time) }) return BlockReason.LISTED
        if (caller.contact) return null
        if (settings.spam && caller.spam) return BlockReason.SPAM
        return BlockReason.UNKNOWN.takeIf { settings.unknown && !caller.unsure }
    }
}
