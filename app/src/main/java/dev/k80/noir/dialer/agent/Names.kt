package dev.k80.noir.dialer.agent

import java.text.Normalizer

enum class Whom { USER, NOT_ME, OPEN }

/** Compares names that were heard, so a few letters may be wrong. */
object Names {
    private val TITLES = setOf("mr", "mrs", "ms", "miss", "mx", "dr", "sir", "madam", "maam", "herr", "frau", "senor", "senora", "monsieur", "madame", "the", "a")

    fun parts(name: String): List<String> = Normalizer.normalize(name, Normalizer.Form.NFKD).lowercase().replace(Regex("\\p{M}+|['’.]"), "")
        .split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() && it !in TITLES }

    /** Whether everything that was said belongs to [name]. "Ms Lopez" belongs to "Maria Lopez", "Maria Smith" does not. */
    fun belongs(said: String, name: String): Boolean {
        val heard = parts(said)
        val whole = parts(name)
        return heard.isNotEmpty() && heard.all { word -> whole.any { alike(word, it) } }
    }

    /** Whom the caller wants. If a name fits both, for example the same last name, the agent has to go on asking. */
    fun whom(said: String, user: List<String>, notMe: List<String>): Whom {
        val mine = user.any { belongs(said, it) }
        val other = notMe.any { belongs(said, it) }
        return if (mine == other) Whom.OPEN else if (mine) Whom.USER else Whom.NOT_ME
    }

    fun alike(one: String, two: String): Boolean {
        val length = minOf(one.length, two.length)
        val wrong = if (length >= 8) 2 else if (length >= 5) 1 else 0
        return one == two || distance(one, two) <= wrong
    }

    private fun distance(one: String, two: String): Int {
        var row = IntArray(two.length + 1) { it }
        for (i in 1..one.length) {
            val next = IntArray(two.length + 1)
            next[0] = i
            for (j in 1..two.length) next[j] = minOf(row[j] + 1, next[j - 1] + 1, row[j - 1] + if (one[i - 1] == two[j - 1]) 0 else 1)
            row = next
        }
        return row[two.length]
    }
}
