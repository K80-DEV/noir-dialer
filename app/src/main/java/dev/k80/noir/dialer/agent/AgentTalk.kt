package dev.k80.noir.dialer.agent

import dev.k80.noir.dialer.rules.AgentAccess
import dev.k80.noir.dialer.rules.Topic
import dev.k80.noir.dialer.rules.Trust
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/** The line to the caller. */
interface Wire {
    /** The caller's next sentence, or null if nothing was said for [millis]. */
    suspend fun hear(millis: Long): String?

    /** Whether the caller speaks right now, or has said more that was not heard yet. */
    fun goesOn(): Boolean = false

    /** Comes back when all was said, or when the caller began to speak. */
    suspend fun say(text: String)

    /** A short sound that shows the line is still there. */
    suspend fun play(sound: WaitSound) = Unit

    /** Calls the user to the phone. True if they take the call. */
    suspend fun fetch(facts: Facts): Boolean
}

/** Fixed sentences, in the user's words if they changed them. */
data class Phrases(
    val greeting: String, val recorded: String, val stillThere: String, val goodbye: String, val notMe: String,
    val notAvailable: String, val moment: String, val again: String, val leaveMessage: String, val stillTrying: String = "", val thinking: String = moment,
) {
    /** Everything that is said word for word in every call. */
    fun fixed(): Set<String> = setOf(opening(), stillThere, goodbye, notMe, notAvailable, moment, again, leaveMessage, stillTrying, thinking).filterTo(HashSet()) { it.isNotBlank() }

    fun opening() = listOf(greeting, recorded).filter { it.isNotBlank() }.joinToString(" ")
}

enum class Ending { MESSAGE, NOT_ME, SPAM, SILENT, TAKEN, TROUBLE,
    /** Not from the agent at all, but from the voicemail box of the carrier. */
    CARRIER }

data class Outcome(val ending: Ending, val facts: Facts, val lines: List<Line>)

/** One conversation of the agent with a caller, from the greeting to the end. Knows nothing of Android, so all of it can be tested. */
class AgentTalk(
    private val wire: Wire,
    private val think: suspend (rules: String, question: String) -> String,
    private val phrases: Phrases,
    private val setting: AgentRules.Setting,
    /** The names the user goes by, and the names of people whom callers wrongly look for here. */
    private val userNames: List<String> = emptyList(),
    private val notMe: List<String> = emptyList(),
    /** Companies that were told before that this is the wrong number. */
    private val toldBefore: List<String> = emptyList(),
    private val trust: Trust? = null,
    /** What this person may know once the code word was said. */
    private val afterCode: () -> Map<Topic, String> = { emptyMap() },
    /** After this time without an answer, the caller hears that the phone still rings. */
    private val stillAfter: Long = 0,
    private val whileThinking: WaitSound = WaitSound.WORDS,
    /** How long the line may be silent before that. */
    private val quietMillis: Long = FILL_MILLIS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onChange: (List<Line>, Facts) -> Unit = { _, _ -> },
) {
    private val lines = ArrayList<Line>()
    private var facts = Facts()
    private var allowed = setting.allowed
    private var tries = 0

    private fun note(caller: Boolean, text: String) { lines += Line(caller, text, clock()); onChange(lines.toList(), facts) }

    private suspend fun say(text: String) {
        if (text.isBlank()) return
        note(false, text)
        wire.say(text)
    }

    private fun end(how: Ending) = Outcome(how, facts, lines.toList())

    suspend fun run(): Outcome {
        val begin = clock()
        say(phrases.opening())
        var silent = 0
        var failed = 0
        var refused = false
        // The answer to a sentence that the caller went on with. It is only said if nothing came after all.
        var kept: Reply? = null
        var more = 0
        while (true) {
            // Nobody should be able to keep the line and the model busy for hours.
            if (clock() - begin > MOST_MILLIS || lines.size > MOST_LINES) { say(phrases.goodbye); return end(Ending.MESSAGE) }
            val words = wire.hear(if (kept != null) 1_500 else if (facts.machine) 4_000 else 7_000)
            if (words == null && kept == null) {
                if (++silent >= 2) {
                    if (lines.any { it.caller }) { say(phrases.goodbye); return end(if (facts.message.isEmpty() && facts.machine) Ending.SPAM else Ending.MESSAGE) }
                    return end(Ending.SILENT)
                }
                say(phrases.stillThere)
                continue
            }
            if (words.isNullOrBlank() && kept == null) continue
            silent = 0
            val reply = if (words.isNullOrBlank()) kept else { note(true, hideCode(words)); answer() }
            kept = null
            if (reply == null) {
                // One failure can be bad luck. After three the caller should not have to go on talking to a wall.
                if (++failed >= 3) { say(phrases.goodbye); return end(Ending.TROUBLE) }
                say(phrases.again)
                continue
            }
            failed = 0
            // Who only stopped to think is not answered in the middle of it.
            if (more < MOST_MORE && wire.goesOn()) { more++; kept = reply; continue }
            more = 0
            facts = reply.facts
            onChange(lines.toList(), facts)
            val whom = if (facts.asksFor.isBlank()) Whom.OPEN else Names.whom(facts.asksFor, userNames, notMe)
            val sameAgain = facts.asksFor.isBlank() && facts.company.isNotBlank() && toldBefore.any { Names.belongs(facts.company, it) }
            if (whom == Whom.NOT_ME || sameAgain) { say(phrases.notMe); return end(Ending.NOT_ME) }
            when {
                reply.next == Next.GOODBYE -> {
                    say(reply.say)
                    return end(if (facts.message.isBlank() && facts.reason.isBlank() || facts.machine && facts.message.isBlank()) Ending.SPAM else Ending.MESSAGE)
                }
                reply.next == Next.CONNECT && setting.canConnect && !refused -> {
                    say(reply.say.ifBlank { phrases.moment })
                    if (fetch()) return end(Ending.TAKEN)
                    refused = true
                    say(phrases.notAvailable)
                }
                // The model has forgotten that nobody comes. It must not promise it again.
                reply.next == Next.CONNECT -> say(phrases.leaveMessage)
                else -> say(reply.say)
            }
        }
    }

    /** Silence would feel like a broken line here too. */
    private suspend fun fetch(): Boolean = coroutineScope {
        val still = launch { if (stillAfter > 0) { delay(stillAfter); runCatching { say(phrases.stillTrying) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it } } }
        try { wire.fetch(facts) } finally { still.cancel() }
    }

    /** The app itself compares the code word. Neither the model nor the transcript ever sees it. */
    private fun hideCode(words: String): String {
        val person = trust ?: return words
        if (person.codeWord.isBlank() || words.split(' ').size > 15 || tries >= 8) return words
        tries++
        if (!AgentAccess.said(words, person)) return words
        allowed = allowed + afterCode()
        return "[the caller said the right code word]"
    }

    private suspend fun answer(): Reply? = coroutineScope {
        val asked = AgentRules.question(lines, facts)
        val thought = async { runCatching { think(AgentRules.rules(setting.copy(allowed = allowed)), asked) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull() }
        // Silence on the phone feels like a broken line.
        val quick = withTimeoutOrNull(quietMillis) { thought.await() to true }
        if (quick == null && whileThinking == WaitSound.WORDS && !wire.goesOn()) wire.say(phrases.thinking)
        val text = quick?.first ?: withTimeoutOrNull(FILL_MILLIS + MOST_THINKING - quietMillis) {
            // Words again and again would be too much, a soft sound is not.
            while (whileThinking.isSound && thought.isActive) {
                if (!wire.goesOn()) {
                    // Nobody waits for the end of a sound once there is an answer.
                    val sound = launch { runCatching { wire.play(whileThinking) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it } }
                    val end = launch { thought.join(); sound.cancel() }
                    sound.join()
                    end.cancel()
                }
                withTimeoutOrNull(SOUND_GAP) { thought.join() }
            }
            thought.await()
        }.also { if (it == null) thought.cancel() }
        text?.let { AgentRules.read(it, facts) }
    }

    private companion object {
        const val FILL_MILLIS = 3_500L
        const val SOUND_GAP = 3_000L
        const val MOST_THINKING = 30_000L
        const val MOST_MILLIS = 10 * 60_000L
        const val MOST_LINES = 80
        const val MOST_MORE = 4
    }
}
