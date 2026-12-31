package dev.k80.noir.dialer.rules

import org.junit.Assert.assertEquals
import org.junit.Test

class AnswerRulesTest {
    private fun plan(settings: AnswerSettings, known: Boolean = false, suspect: Boolean = false, emergency: Boolean = false, other: Boolean = false, sim: String = "1") =
        AnswerRules.plan(known, suspect, emergency, other, sim, settings)

    @Test fun theUserDecidesWhomTheAgentAnswers() {
        val on = AnswerSettings(on = true, voicemail = true)
        assertEquals(Plan.RING, plan(AnswerSettings(screens = Screens.ALL, voicemail = true)))
        assertEquals(Plan.RING_THEN_AGENT, plan(on))
        assertEquals(Plan.SCREEN, plan(on.copy(screens = Screens.UNKNOWN)))
        assertEquals(Plan.RING_THEN_AGENT, plan(on.copy(screens = Screens.UNKNOWN), known = true))
        assertEquals(Plan.SCREEN, plan(on.copy(screens = Screens.SUSPECTS), suspect = true))
        assertEquals(Plan.RING_THEN_AGENT, plan(on.copy(screens = Screens.SUSPECTS)))
        assertEquals(Plan.SCREEN, plan(on.copy(sims = listOf("2")), known = true, sim = "2"))
    }

    @Test fun helpAndSecondCallsNeverGetTheAgent() {
        val all = AnswerSettings(true, Screens.ALL, true, listOf("1"))
        assertEquals(Plan.RING, plan(all, emergency = true))
        assertEquals(Plan.RING, plan(all, other = true))
    }

    @Test fun whoMayAlwaysRingIsNotScreened() {
        val all = AnswerSettings(true, Screens.ALL, false, listOf("1"))
        assertEquals(Plan.RING, AnswerRules.plan(true, false, false, false, "1", all, always = true))
        assertEquals(Plan.RING_THEN_AGENT, AnswerRules.plan(true, false, false, false, "1", all.copy(voicemail = true), always = true))
        val numbers = listOf("+15550100123")
        assertEquals(true, AnswerRules.always("5550100123", numbers, forged = false))
        assertEquals("a faked number", false, AnswerRules.always("+15550100123", numbers, forged = true))
        assertEquals(false, AnswerRules.always("+15550100124", numbers, forged = false))
        assertEquals("a hidden number", false, AnswerRules.always("", numbers, forged = false))
    }

    @Test fun hiddenCallsOfOtherApps() {
        fun runs(app: String, category: String = "", type: Int = 0, ongoing: Boolean = true, foreground: Boolean = true, counts: Boolean = false, talking: Boolean = true) =
            AppCallRules.runs(AppCallRules.Seen(app, category, type, ongoing, foreground, counts), talking, "dev.k80.noir.dialer")
        assertEquals(true, runs("com.discord"))
        assertEquals(false, runs("com.discord", talking = false))
        assertEquals(false, runs("com.discord", foreground = false))
        assertEquals(true, runs("some.app", type = 2))
        assertEquals(false, runs("com.whatsapp", "call", 1))
        assertEquals(true, runs("some.app", "call", counts = true, foreground = false))
        assertEquals(false, runs("some.music"))
        assertEquals(false, runs("dev.k80.noir.android", "call", 2, counts = true))
        for (own in listOf("dev.k80.noir.dialer", "dev.k80.noir.dialer.helper", "com.google.android.dialer")) assertEquals(false, runs(own, "call", 2))
    }

    @Test fun onlyBusyLinesAreCalledAgain() {
        assertEquals(true, RedialRules.again(true, false, false, "+15550100123", 2, 3))
        assertEquals(false, RedialRules.again(true, false, false, "+15550100123", 3, 3))
        assertEquals(false, RedialRules.again(false, false, false, "+15550100123", 0, 3))
        assertEquals(false, RedialRules.again(true, false, true, "112", 0, 3))
        assertEquals(false, RedialRules.again(true, true, false, "+15550100123", 0, 3))
    }

    @Test fun theDayIsToldWithoutReasons() {
        assertEquals("Monday: free", DayText.day("Monday", emptyList()))
        assertEquals("Monday: busy 09:00-11:30, 14:05-15:00", DayText.day("Monday", listOf(Busy(845, 900), Busy(540, 600), Busy(600, 690), Busy(550, 560), Busy(5, 5))))
    }
}
