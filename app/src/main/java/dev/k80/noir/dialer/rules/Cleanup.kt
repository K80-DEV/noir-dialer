package dev.k80.noir.dialer.rules

/** Which recordings are old enough to go. Those with a star or a note always stay. */
object Cleanup {
    data class Item(val id: Long, val started: Long, val keep: Boolean)

    fun old(items: List<Item>, days: Int, now: Long): List<Long> =
        if (days <= 0) emptyList() else items.filter { !it.keep && it.started < now - days * 86_400_000L }.map { it.id }
}
