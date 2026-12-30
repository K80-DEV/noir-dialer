package dev.k80.noir.dialer.rules

/** Lightweight T9 keypad encoding and matching for contacts. */
object T9 {
    fun encode(text: String): String = buildString(text.length) {
        for (ch in text.lowercase()) {
            when (ch) {
                'a', 'b', 'c' -> append('2')
                'd', 'e', 'f' -> append('3')
                'g', 'h', 'i' -> append('4')
                'j', 'k', 'l' -> append('5')
                'm', 'n', 'o' -> append('6')
                'p', 'q', 'r', 's' -> append('7')
                't', 'u', 'v' -> append('8')
                'w', 'x', 'y', 'z' -> append('9')
                in '0'..'9' -> append(ch)
            }
        }
    }

    fun matches(query: String, name: String, number: String): Boolean {
        val digits = query.filter { it in '0'..'9' }
        if (digits.length < 2) return false
        if (Numbers.clean(number).contains(digits)) return true
        if (encode(name).contains(digits)) return true
        // Match initials/word starts (e.g. "56" for "John Smith" or "46" for "G M")
        val words = name.split(Regex("\\s+")).filter { it.isNotEmpty() }
        return words.any { encode(it).startsWith(digits) }
    }
}
