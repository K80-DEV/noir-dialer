package dev.k80.noir.dialer.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerRulesQueueTest {
    private val settings = AnswerSettings(on = true, screens = Screens.UNKNOWN, voicemail = true, sims = listOf("sim2"))

    @Test
    fun queuesScreenedCallWhenAgentIsBusyOnAnotherCall() {
        assertEquals(
            Plan.SCREEN,
            AnswerRules.plan(known = false, suspect = false, emergency = false, otherCall = true, sim = "sim1", settings = settings, agentBusy = true),
        )
    }

    @Test
    fun ringsNormallyWhenUserIsOnPersonalCall() {
        assertEquals(
            Plan.RING,
            AnswerRules.plan(known = false, suspect = false, emergency = false, otherCall = true, sim = "sim1", settings = settings, agentBusy = false),
        )
    }

    @Test
    fun emergencyAlwaysRingsEvenWhenAgentIsBusy() {
        assertEquals(
            Plan.RING,
            AnswerRules.plan(known = false, suspect = true, emergency = true, otherCall = true, sim = "sim2", settings = settings, agentBusy = true),
        )
    }

    @Test
    fun quietWindowHandlesOvernightWrapAround() {
        assertTrue(AnswerRules.quietActive(nowMinutes = 23 * 60, fromMinutes = 22 * 60, untilMinutes = 7 * 60))
        assertTrue(AnswerRules.quietActive(nowMinutes = 2 * 60, fromMinutes = 22 * 60, untilMinutes = 7 * 60))
        assertFalse(AnswerRules.quietActive(nowMinutes = 12 * 60, fromMinutes = 22 * 60, untilMinutes = 7 * 60))
    }
}
