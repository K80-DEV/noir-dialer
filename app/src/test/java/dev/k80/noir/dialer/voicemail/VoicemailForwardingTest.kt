package dev.k80.noir.dialer.voicemail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicemailForwardingTest {
    private val us = VoicemailForwarding.byIso("us")

    @Test
    fun tMobileFormatsLeadingOneAndDelay() {
        val tmo = us.carriers.first { it.name == "T-Mobile" }
        assertEquals("**004*15551234567#", tmo.activateCode(ForwardMode.ALL_CONDITIONAL, "(555) 123-4567"))
        assertEquals("**61*15551234567**15#", tmo.activateCode(ForwardMode.NO_ANSWER, "5551234567", delaySeconds = 15))
        assertEquals("##004#", tmo.disableCode(ForwardMode.ALL_CONDITIONAL))
    }

    @Test
    fun tMobileDoesNotDuplicateLeadingOne() {
        val tmo = us.carriers.first { it.name == "T-Mobile" }
        assertEquals("**67*15551234567#", tmo.activateCode(ForwardMode.BUSY, "+1 555 123 4567"))
    }

    @Test
    fun verizonUsesStar71AndStar73() {
        val vzw = us.carriers.first { it.name == "Verizon" }
        assertEquals("*715551234567", vzw.activateCode(ForwardMode.ALL_CONDITIONAL, "555-123-4567"))
        assertEquals("*73", vzw.disableCode(ForwardMode.ALL_CONDITIONAL))
    }

    @Test
    fun attUsesStar61AndHash61() {
        val att = us.carriers.first { it.name == "AT&T Wireless" }
        assertEquals("*61*5551234567#", att.activateCode(ForwardMode.NO_ANSWER, "555-123-4567"))
        assertEquals("#61#", att.disableCode(ForwardMode.NO_ANSWER))
    }

    @Test
    fun emptyNumberProducesEmptyActivationCode() {
        val tmo = us.carriers.first { it.name == "T-Mobile" }
        assertEquals("", tmo.activateCode(ForwardMode.ALL_CONDITIONAL, "   "))
    }

    @Test
    fun unknownIsoFallsBackCleanly() {
        val fallback = VoicemailForwarding.byIso("zz")
        assertTrue(fallback.carriers.isNotEmpty())
    }
}
