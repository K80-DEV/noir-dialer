package dev.k80.noir.dialer.rules

enum class RecordWhom { NOBODY, EVERYONE, UNKNOWN, CONTACTS, CHOSEN }

data class RecordSettings(
    val whom: RecordWhom = RecordWhom.NOBODY,
    val incoming: Boolean = true,
    val outgoing: Boolean = true,
    val always: List<String> = emptyList(),
    val never: List<String> = emptyList(),
)

object RecordRules {
    fun records(number: String, contact: Boolean, incoming: Boolean, emergency: Boolean, settings: RecordSettings): Boolean {
        if (emergency) return false
        if (settings.never.any { Numbers.relaxed(it, number) }) return false
        if (settings.whom == RecordWhom.NOBODY) return false
        if (settings.always.any { Numbers.relaxed(it, number) }) return true
        if (if (incoming) !settings.incoming else !settings.outgoing) return false
        return when (settings.whom) {
            RecordWhom.EVERYONE -> true
            RecordWhom.UNKNOWN -> !contact
            RecordWhom.CONTACTS -> contact
            else -> false
        }
    }
}
