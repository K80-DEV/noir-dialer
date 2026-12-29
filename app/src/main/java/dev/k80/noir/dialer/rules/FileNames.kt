package dev.k80.noir.dialer.rules

import java.time.LocalDateTime
import java.time.ZoneId

/** Reads date and number out of the names other recorders give their files. */
object FileNames {
    data class Found(val number: String, val at: Long?, val incoming: Boolean?)

    private val DATE = Regex("""(20\d\d)[-_.]?([01]\d)[-_.]?([0-3]\d)[-_ T.]?([0-2]\d)[-_.:h]?([0-5]\d)(?:[-_.:m]?([0-5]\d))?""")
    private val NUMBER = Regex("""\+?\d[\d ()-]{4,18}\d""")

    fun read(name: String, zone: ZoneId): Found {
        val plain = name.substringBeforeLast('.')
        val date = DATE.find(plain)
        val at = date?.let { found ->
            val parts = found.groupValues.drop(1).map { it.toIntOrNull() ?: 0 }
            runCatching { LocalDateTime.of(parts[0], parts[1], parts[2], parts[3], parts[4], parts[5]).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
        }
        // The digits of the date are not a phone number.
        val rest = if (at != null) plain.replaceRange(date.range, "|") else plain
        val words = rest.lowercase().split(Regex("[^a-z]+"))
        val incoming = when {
            words.any { it in setOf("in", "incoming", "inbound") } -> true
            words.any { it in setOf("out", "outgoing", "outbound") } -> false
            else -> null
        }
        return Found(NUMBER.find(rest)?.value?.let(Numbers::clean).orEmpty(), at, incoming)
    }
}
