package dev.k80.noir.dialer.agent

import dev.k80.noir.dialer.rules.Topic
import dev.k80.noir.dialer.rules.Trust
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentTest {
    private val phrases = Phrases("Hello.", "Recorded.", "Still there?", "Bye.", "Wrong number.", "Not available.", "One moment.", "Again?", "Leave a message.")
    private val setting = AgentRules.Setting(Role.SCREEN, "Robin", canConnect = true)

    /** null stands for silence. */
    private class Fake(vararg words: String?, val takes: Boolean = false) : Wire {
        val said = ArrayList<String>()
        var rang = 0
        private val words = ArrayDeque(words.toList())
        override suspend fun hear(millis: Long) = words.removeFirstOrNull()
        override suspend fun say(text: String) { said += text }
        override suspend fun fetch(facts: Facts): Boolean { rang++; return takes }
    }

    private fun answers(vararg all: String): suspend (String, String) -> String { val rest = ArrayDeque(all.toList()); return { _, _ -> rest.removeFirst() } }

    @Test fun aMessageIsTaken() = runTest {
        val wire = Fake("Hi, this is Sam from the garage.", "Tell them the car is ready.")
        val end = AgentTalk(wire, answers(
            """{"say": "Hello Sam! What is it about?", "next": "go_on", "name": "Sam", "company": "Garage"}""",
            """```json
            {"say": "I will pass it on.", "next": "goodbye", "message": "The car is ready.", "reason": "Car"}
            ```""",
        ), phrases, setting).run()
        assertEquals(Ending.MESSAGE, end.ending)
        assertEquals(Facts("Sam", "Garage", "Car", "", "The car is ready."), end.facts)
        assertEquals(listOf("Hello. Recorded.", "Hello Sam! What is it about?", "I will pass it on."), wire.said)
        assertEquals(5, end.lines.size)
    }

    @Test fun wrongPeopleAreSentAway() = runTest {
        val wire = Fake("Is Ms Lopes there?")
        val ask = answers("""{"say": "What is it about?", "next": "go_on", "asks_for": "Ms Lopes", "company": "Quick Collections"}""", "")
        assertEquals(Ending.NOT_ME, AgentTalk(wire, ask, phrases, setting, listOf("Robin Smith"), listOf("Maria Lopez")).run().ending)
        assertEquals("Wrong number.", wire.said.last())
        // The next time they call from another number and do not say whom they want.
        val again = answers("""{"say": "Who?", "next": "go_on", "company": "Quick Collection"}""")
        assertEquals(Ending.NOT_ME, AgentTalk(Fake("Quick Collection here"), again, phrases, setting, toldBefore = listOf("Quick Collections")).run().ending)
    }

    @Test fun whoWaitsForTheUserHearsThatItStillRings() = runTest {
        val connect = """{"say": "I will see.", "next": "connect", "name": "Sam"}"""
        class Slow(val rings: Long) : Wire {
            val said = ArrayList<String>()
            private val words = ArrayDeque(listOf("Sam here"))
            override suspend fun hear(millis: Long) = words.removeFirstOrNull()
            override suspend fun say(text: String) { said += text }
            override suspend fun fetch(facts: Facts): Boolean { delay(rings); return true }
        }
        val still = phrases.copy(stillTrying = "Still trying.")
        for ((rings, heard) in listOf(5_000L to false, 20_000L to true)) {
            val wire = Slow(rings)
            assertEquals(Ending.TAKEN, AgentTalk(wire, answers(connect), still, setting, stillAfter = 12_500).run().ending)
            assertEquals(heard, "Still trying." in wire.said)
        }
        // No voice at that moment does not end the call.
        val broken = object : Wire {
            override suspend fun hear(millis: Long) = "Sam here"
            override suspend fun say(text: String) { if (text == "Still trying.") throw java.io.IOException("No voice") }
            override suspend fun fetch(facts: Facts): Boolean { delay(20_000); return true }
        }
        assertEquals(Ending.TAKEN, AgentTalk(broken, answers(connect), still, setting, stillAfter = 12_500).run().ending)
    }

    @Test fun aSoftSoundIsHeardWhileTheAgentThinks() = runTest {
        class Sounds : Wire {
            val said = ArrayList<String>()
            var played = 0
            private val words = ArrayDeque(listOf("Hi"))
            override suspend fun hear(millis: Long) = words.removeFirstOrNull()
            override suspend fun say(text: String) { said += text }
            override suspend fun play(sound: WaitSound) { played++; if (played == 2) throw java.io.IOException("No line") }
            override suspend fun fetch(facts: Facts) = false
        }
        for ((sound, times) in listOf(WaitSound.CHIME to 2, WaitSound.NOTHING to 0)) {
            val wire = Sounds()
            AgentTalk(wire, { _, _ -> delay(13_000); """{"say": "Bye", "next": "goodbye", "reason": "x"}""" }, phrases, setting, whileThinking = sound, quietMillis = 8_000).run()
            assertEquals(listOf("Hello. Recorded.", "Bye"), wire.said)
            assertEquals(times, wire.played)
        }
        // A quick answer comes after plain silence.
        val quick = Sounds()
        AgentTalk(quick, { _, _ -> delay(6_000); """{"say": "Bye", "next": "goodbye", "reason": "x"}""" }, phrases, setting, whileThinking = WaitSound.CHIME, quietMillis = 8_000).run()
        assertEquals(0, quick.played)
        // Quiet, short, and without a click at either end.
        for (sound in WaitSound.entries.filter { it.isSound && it != WaitSound.OWN }) {
            val bytes = sound.sound()
            val values = (0 until bytes.size / 2).map { ((bytes[2 * it + 1].toInt() shl 8) or (bytes[2 * it].toInt() and 0xFF)) }
            assertTrue(values.maxOf { kotlin.math.abs(it) } in 1_000..6_000)
            assertTrue(values.size < 2 * WaitSound.RATE && kotlin.math.abs(values.first()) < 50 && kotlin.math.abs(values.last()) < 200)
        }
    }

    @Test fun anAnswerEndsALongSound() = runTest {
        var ended = 0L
        val wire = object : Wire {
            private val words = ArrayDeque(listOf("Hi"))
            override suspend fun hear(millis: Long) = words.removeFirstOrNull()
            override suspend fun say(text: String) { if (text == "Bye") ended = testScheduler.currentTime }
            override suspend fun play(sound: WaitSound) = delay(60_000)
            override suspend fun fetch(facts: Facts) = false
        }
        AgentTalk(wire, { _, _ -> delay(10_000); """{"say": "Bye", "next": "goodbye", "reason": "x"}""" }, phrases, setting, whileThinking = WaitSound.OWN, quietMillis = 8_000).run()
        assertEquals(10_000, ended)
    }

    @Test fun theUsersOwnSoundIsShortAndQuiet() {
        val loud = ByteArray(20 * WaitSound.RATE * 2) { if (it < 4_000) 0 else if (it % 2 == 1) 0x7F else 0 }
        val made = OwnSound.quiet(loud)
        assertTrue(made.size in WaitSound.RATE * 2..OwnSound.MOST_SECONDS * WaitSound.RATE * 2)
        assertTrue((0 until made.size / 2).maxOf { kotlin.math.abs((made[2 * it + 1].toInt() shl 8) or (made[2 * it].toInt() and 0xFF)) } < 6_000)
        assertEquals(0, OwnSound.quiet(ByteArray(1_000)).size)
    }

    @Test fun onlyFixedSentencesAreKept() {
        val folder = java.nio.file.Files.createTempDirectory("voice").toFile()
        try {
            val cache = VoiceCache(folder, phrases.fixed())
            assertNull(cache.open(phrases.opening()))
            cache.keep(phrases.opening(), byteArrayOf(1, 2, 3, 4, 5, 6))
            cache.keep("Sam, the car is ready.", byteArrayOf(1, 2, 3, 4, 5, 6))
            cache.keep("Bye.", byteArrayOf(1, 2))
            assertEquals(1, folder.listFiles()!!.size)
            val next = VoiceCache(folder, phrases.fixed())
            assertEquals(6, next.open("Hello. Recorded.")!!.readBytes().size)
            assertNull(next.open("Sam, the car is ready."))
            assertEquals(listOf("Hello. Recorded."), next.used)
        } finally { folder.deleteRecursively() }
    }

    @Test fun theUserIsFetchedOnce() = runTest {
        val connect = """{"say": "I will see.", "next": "connect", "name": "Sam", "reason": "Car"}"""
        val wire = Fake("Sam here", takes = true)
        assertEquals(Ending.TAKEN, AgentTalk(wire, answers(connect), phrases, setting).run().ending)
        val busy = Fake("Sam here", "Try again!", "Fine, bye")
        AgentTalk(busy, answers(connect, connect, """{"say": "Bye", "next": "goodbye"}"""), phrases, setting).run()
        assertEquals(1, busy.rang)
        assertEquals(listOf("Hello. Recorded.", "I will see.", "Not available.", "Leave a message.", "Bye"), busy.said)
    }

    @Test fun silenceAndTroubleEndTheCall() = runTest {
        assertEquals(Ending.SILENT, AgentTalk(Fake(null, null), answers(), phrases, setting).run().ending)
        val wire = Fake("a", "b", "c")
        assertEquals(Ending.TROUBLE, AgentTalk(wire, { _, _ -> error("no model") }, phrases, setting).run().ending)
        assertEquals(listOf("Hello. Recorded.", "Again?", "Again?", "Bye."), wire.said)
    }

    @Test fun aSlowModelIsCoveredUp() = runTest {
        val wire = Fake("Hi")
        AgentTalk(wire, { _, _ -> delay(5_000); """{"say": "Bye", "next": "goodbye", "reason": "x"}""" }, phrases, setting).run()
        assertEquals(listOf("Hello. Recorded.", "One moment.", "Bye"), wire.said)
    }

    @Test fun theCodeWordOpensAndStaysSecret() = runTest {
        val seen = ArrayList<Pair<String, String>>()
        val replies = ArrayDeque(listOf("""{"say": "Code?", "next": "go_on"}""", """{"say": "Free at six.", "next": "goodbye", "reason": "x"}"""))
        val end = AgentTalk(Fake("When are they free?", "purple cheese"), { rules, question -> seen += rules to question; replies.removeFirst() }, phrases, setting,
            trust = Trust("+15550100123", setOf(Topic.CALL_BACK_TIME), "purple cheese"), afterCode = { mapOf(Topic.CALL_BACK_TIME to "after six") }).run()
        assertFalse(seen[0].first.contains("after six"))
        assertTrue(seen[1].first.contains("after six"))
        assertFalse(seen[1].second.contains("purple"))
        assertFalse(end.lines.any { "purple" in it.text })
    }

    @Test fun strangersDoNotLearnTheName() {
        val rules = AgentRules.rules(setting)
        assertTrue("Never say, confirm or deny the name" in rules)
        assertTrue("- Nothing." in rules)
    }

    @Test fun theMessageIsInTheLanguageOfTheUser() {
        val rules = AgentRules.rules(setting.copy(language = "German"))
        assertTrue("always in German, also if" in rules && "Speak German." in rules)
        assertTrue("$" + "{" !in rules)
    }

    @Test fun oddAnswersOfModels() {
        val old = Facts(name = "Sam", message = "Call back")
        assertEquals(Reply("Sure.", Next.GO_ON, old), AgentRules.read("Sure.", old))
        assertEquals("He said \"no\" é", AgentRules.read("""<think>{"say": "x"}</think>{"say": "He said \"no\" \u00e9"}""", old)!!.say)
        assertEquals(old, AgentRules.read("""{"say": "a", "name": "", "message": null}""", old)!!.facts)
        assertNull(AgentRules.read("""{"say": "half a sent""", old))
        assertNull(AgentRules.read("", old))
        assertEquals("""{"known": {"name": "a \"b\"", "company": "", "reason": "", "asks_for": "", "message": ""}, "call": [{"caller": "x\\y z"}]}""",
            AgentRules.question(listOf(Line(true, "x\\y\nz", 0)), Facts(name = "a \"b\"")))
    }

    @Test fun namesAreHeardWithMistakes() {
        assertTrue(Names.belongs("Mrs. Lopes", "Maria López"))
        assertFalse(Names.belongs("Maria Smith", "Maria Lopez"))
        assertFalse(Names.belongs("Mr", "Maria Lopez"))
        assertFalse(Names.belongs("Kim", "Tim"))
        assertEquals(Whom.USER, Names.whom("Robin", listOf("Robin Smith"), listOf("Maria Smith")))
        assertEquals("the same last name decides nothing", Whom.OPEN, Names.whom("Smith", listOf("Robin Smith"), listOf("Maria Smith")))
        assertEquals(Whom.OPEN, Names.whom("Alex", listOf("Robin"), listOf("Maria")))
    }

    private fun tone(millis: Int, loud: Double, noise: Double = 0.002) = List(millis / SpeechCutter.MILLIS) { part ->
        val random = Random(part)
        ByteArray(SpeechCutter.PART).also { for (i in 0 until it.size / 2) {
            val value = ((loud * sin(2 * PI * 200 * i / SpeechCutter.RATE) + noise * (random.nextDouble() * 2 - 1)) * 32767).toInt()
            it[2 * i] = value.toByte(); it[2 * i + 1] = (value shr 8).toByte()
        } }
    }

    @Test fun sentencesAreCutAtPauses() {
        val cutter = SpeechCutter()
        val sound = tone(1000, 0.0) + tone(900, 0.2) + tone(300, 0.0) + tone(600, 0.2) + tone(1500, 0.0) + tone(60, 0.4) + tone(1000, 0.0) + tone(800, 0.1) + tone(1000, 0.0)
        val found = sound.mapNotNull(cutter::add).map { it.size / SpeechCutter.PART * SpeechCutter.MILLIS }
        assertEquals("$found", 2, found.size)
        assertTrue("$found", found[0] in 2400..2900 && found[1] in 1400..1900)
    }

    @Test fun whoStopsToThinkIsNotCutOff() {
        val cutter = SpeechCutter(SpeechCutter.TALK_END_MILLIS)
        assertEquals(1, (tone(1000, 0.0) + tone(900, 0.2) + tone(1000, 0.0) + tone(900, 0.2) + tone(1600, 0.0)).mapNotNull(cutter::add).size)
    }

    private class GoesOn(vararg words: String?, private val on: ArrayDeque<Boolean>) : Wire {
        val said = ArrayList<String>()
        private val words = ArrayDeque(words.toList())
        override fun goesOn() = on.removeFirstOrNull() ?: false
        override suspend fun hear(millis: Long) = words.removeFirstOrNull()
        override suspend fun say(text: String) { said += text }
        override suspend fun fetch(facts: Facts) = false
    }

    @Test fun theAgentWaitsForTheRestOfTheSentence() = runTest {
        val wire = GoesOn("Please tell her", "that the car is ready.", on = ArrayDeque(listOf(true, false)))
        val end = AgentTalk(wire, answers("""{"say": "Tell her what?", "next": "go_on"}""", """{"say": "I will tell her. Goodbye!", "next": "goodbye", "message": "The car is ready"}"""), phrases, setting).run()
        assertTrue("${wire.said}", "Tell her what?" !in wire.said && "I will tell her. Goodbye!" in wire.said)
        assertEquals(2, end.lines.count { it.caller })
    }

    @Test fun afterACoughTheAnswerIsStillSaid() = runTest {
        val wire = GoesOn("It is Sam.", null, on = ArrayDeque(listOf(true, false)))
        AgentTalk(wire, answers("""{"say": "Hello Sam! Goodbye!", "next": "goodbye", "name": "Sam"}"""), phrases, setting).run()
        assertTrue("${wire.said}", "Hello Sam! Goodbye!" in wire.said)
    }

    @Test fun aNoisyLineIsNotAVoice() {
        val cutter = SpeechCutter()
        assertTrue((tone(8000, 0.0, 0.02)).mapNotNull(cutter::add).isEmpty())
        assertEquals(1, (tone(1000, 0.3, 0.02) + tone(1500, 0.0, 0.02)).mapNotNull(cutter::add).size)
    }
}
