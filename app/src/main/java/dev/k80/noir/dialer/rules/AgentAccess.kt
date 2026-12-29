package dev.k80.noir.dialer.rules

import java.text.Normalizer

/** What the agent may tell a caller. Nothing of this is on until the user allows it. */
enum class Topic { FREE_OR_BUSY, CALL_BACK_TIME, CALENDAR_TIMES, WHERE, OWN_TEXT }

/** How a caller shows that the number on the screen is really theirs. The user chooses it for each person. */
enum class Proof { EITHER, BOTH, CARRIER, CODE, NONE }

/** What the user has allowed for one person. */
data class Trust(val number: String, val topics: Set<Topic>, val codeWord: String = "", val text: String = "", val proof: Proof = Proof.EITHER)

object AgentAccess {
    /**
     * The topics for this caller. A number on the screen proves nothing, because it can be faked.
     * So more than a message needs the proof that the user has chosen for this person.
     */
    fun topics(number: String, genuine: Boolean?, saidCode: Boolean, trusted: List<Trust>): Set<Topic> {
        val person = person(number, trusted) ?: return emptySet()
        val proven = when (person.proof) {
            // Whoever does not trust the carrier does not trust its warning either.
            Proof.CODE -> saidCode
            // For all others, a number that the carrier calls faked stays a stranger.
            Proof.EITHER -> genuine == true || genuine == null && saidCode
            Proof.BOTH -> genuine == true && saidCode
            Proof.CARRIER -> genuine == true
            Proof.NONE -> genuine != false
        }
        return if (proven) person.topics else emptySet()
    }

    fun person(number: String, trusted: List<Trust>): Trust? = trusted.firstOrNull { Numbers.relaxed(it.number, number) }

    /** Whether the code word was said. The app compares it itself, so no clever sentence can talk a model into it. */
    fun said(words: String, person: Trust): Boolean {
        val code = plain(person.codeWord)
        // A short code would turn up by accident.
        return code.replace(" ", "").length >= SHORTEST && " ${plain(words)} ".contains(" $code ")
    }

    private fun plain(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKD).lowercase()
        .replace(Regex("\\p{M}+"), "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    const val SHORTEST = 6
}
