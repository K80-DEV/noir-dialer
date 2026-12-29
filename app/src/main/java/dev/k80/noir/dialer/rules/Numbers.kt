package dev.k80.noir.dialer.rules

/** Compares phone numbers as people write them: with spaces, with 00 or +, with or without the country. */
object Numbers {
    /** Digits only, with a leading + for an international number. Star codes keep their signs. */
    fun clean(number: String): String {
        val text = number.trim().removePrefix("tel:").removePrefix("sip:").substringBefore(';')
        // An address of internet telephony has no digits to compare.
        if ('@' in text) return text.lowercase()
        val signs = text.mapNotNull { sign ->
            when {
                sign.isDigit() -> Character.digit(sign, 10).digitToChar()
                sign == '+' || sign == '*' || sign == '#' -> sign
                else -> null
            }
        }.joinToString("")
        val plus = signs.startsWith("+")
        val rest = signs.filter { it != '+' }
        return when {
            plus -> "+$rest"
            rest.startsWith("00") && rest.length > 8 -> "+" + rest.drop(2)
            else -> rest
        }
    }

    fun exact(a: String, b: String) = clean(a).let { it.isNotEmpty() && it == clean(b) }

    /** The same line, even if only one of the two carries its country code. */
    fun relaxed(a: String, b: String): Boolean {
        val one = clean(a)
        val two = clean(b)
        if (one.isEmpty() || two.isEmpty()) return false
        if (one == two) return true
        if ('@' in one || '@' in two) return false
        if (one.startsWith("+") && two.startsWith("+")) return false
        val (short, long) = listOf(one, two).map { it.trimStart('+', '0') }.sortedBy { it.length }
        // Short service numbers must never match the end of a normal one.
        return short.length >= LINE && long.endsWith(short) && long.length - short.length <= COUNTRY
    }

    private const val LINE = 7
    private const val COUNTRY = 4
}
