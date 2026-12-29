package dev.k80.noir.dialer.rules

/** Reads lists of phone numbers as they are found: one per line, CSV with any column order, with or without country code. */
object SpamText {
    private val NUMBER = Regex("""\+?[\d(][\d ().-]{5,20}\d""")

    /** The number in a line, with its country. [country] such as +1 is for numbers without one. */
    fun number(line: String, country: String): String? {
        if (line.startsWith("#")) return null
        for (field in line.split(',', ';', '\t')) {
            val text = field.trim().trim('"').trim()
            // Dates have the same signs as phone numbers.
            if (DATE.containsMatchIn(text) || !NUMBER.matches(text)) continue
            val clean = Numbers.clean(text)
            if (clean.startsWith("+")) { if (clean.length in 8..16) return clean else continue }
            val code = country.filter(Char::isDigit)
            val own = clean.trimStart('0')
            if (own.length !in 7..15) continue
            return if (code.isEmpty()) clean else if (code == "1" && own.length == 11 && own.startsWith("1")) "+$own" else "+$code$own"
        }
        return null
    }

    /** How often each number appears. A single report can be a mistake, or hit somebody whose number was only faked. */
    fun count(lines: Sequence<String>, country: String, into: MutableMap<String, Int>, most: Int) {
        for (line in lines) {
            val number = number(line.take(400), country) ?: continue
            if (number in into || into.size < most) into[number] = (into[number] ?: 0) + 1
        }
    }

    private val DATE = Regex("""^\d{4}-\d{1,2}-\d{1,2}|^\d{1,2}[./]\d{1,2}[./]\d{2,4}""")
}
