package dev.k80.noir.dialer.rules

/** Calls again while the line is busy. [tries] counts the calls that were already made by itself. */
object RedialRules {
    fun again(busy: Boolean, incoming: Boolean, emergency: Boolean, number: String, tries: Int, most: Int): Boolean =
        busy && !incoming && !emergency && Numbers.clean(number).length > 2 && tries < most
}
