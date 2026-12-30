package dev.k80.noir.dialer.rules

import java.time.DayOfWeek
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RulesTest {
    // 2027-01-04 is a Monday.
    private fun monday(hour: Int, minute: Int = 0) = LocalDateTime.of(2027, 1, 4, hour, minute)
    private val noon = monday(12)

    @Test fun numbersMatchAsPeopleWriteThem() {
        assertEquals("+15550100123", Numbers.clean("+1 (555) 010-0123"))
        assertEquals("+4930555012", Numbers.clean("0049 30 555012"))
        assertTrue(Numbers.relaxed("+1 555 010 0123", "555-010-0123"))
        assertTrue(Numbers.relaxed("+49 30 5550123", "030 5550123"))
        assertFalse(Numbers.exact("+1 555 010 0123", "555-010-0123"))
        assertFalse(Numbers.relaxed("911", "+15550100911"))
        assertFalse(Numbers.relaxed("+15550100123", "+445550100123"))
        assertFalse(Numbers.relaxed("", ""))
        // Two numbers of the same length that differ at the end are two people.
        assertFalse(Numbers.relaxed("555-010-0123", "555-010-0199"))
        assertFalse(Numbers.relaxed("+15550100123", "+15550100199"))
    }

    @Test fun schedulesRunPastMidnight() {
        val night = Schedule(setOf(DayOfWeek.MONDAY), 22 * 60, 6 * 60)
        assertTrue(night.covers(monday(23)))
        assertTrue(night.covers(monday(5).plusDays(1)))
        assertFalse(night.covers(monday(5)))
        assertFalse(night.covers(monday(6).plusDays(1)))
        assertTrue(Schedule().covers(noon))
    }

    @Test fun blockingNeverStopsHelp() {
        val all = BlockSettings(listOf(BlockEntry("5550100123")), hidden = true, unknown = true, spam = true)
        assertEquals(BlockReason.LISTED, BlockRules.reason(Caller("+15550100123", contact = true), all, noon))
        assertEquals(BlockReason.HIDDEN, BlockRules.reason(Caller(""), all, noon))
        assertEquals(BlockReason.SPAM, BlockRules.reason(Caller("+15550100199", spam = true), all, noon))
        assertEquals(BlockReason.UNKNOWN, BlockRules.reason(Caller("+15550100199"), all, noon))
        assertNull(BlockRules.reason(Caller("+15550100199", contact = true, spam = true), all, noon))
        assertNull(BlockRules.reason(Caller("+15550100123", emergency = true), all, noon))
        assertNull(BlockRules.reason(Caller("", emergencyCallback = true), all, noon))
        assertNull(BlockRules.reason(Caller("+15550100123"), all.copy(allowed = listOf("5550100123")), noon))
        assertNull(BlockRules.reason(Caller(""), BlockSettings(), noon))
    }

    @Test fun rangesAndTimesCount() {
        val range = BlockSettings(listOf(BlockEntry("+1555", Match.STARTS, Schedule(from = 9 * 60, until = 17 * 60))))
        assertEquals(BlockReason.LISTED, BlockRules.reason(Caller("+15550100123"), range, noon))
        assertNull(BlockRules.reason(Caller("+15550100123"), range, monday(18)))
        assertNull(BlockRules.reason(Caller("+16660100123"), range, noon))
        assertFalse(BlockEntry("", Match.STARTS).fits("+15550100123", noon))
    }

    @Test fun theClosestDialPlanWins() {
        val plans = listOf(DialPlan("+49", Match.STARTS, "sip"), DialPlan("+4930", Match.STARTS, "two"), DialPlan("+49305550123", Match.EXACT, "one"))
        val all = setOf("one", "two", "sip")
        assertEquals("one", DialPlans.account("+49 30 5550123", plans, all, false))
        assertEquals("two", DialPlans.account("+49 30 111", plans, all, false))
        assertEquals("sip", DialPlans.account("+49 30 111", plans, setOf("one", "sip"), false))
        assertNull(DialPlans.account("+1555", plans, all, false))
        assertNull(DialPlans.account("+49 30 111", plans, all, true))
    }

    @Test fun recordingFollowsTheRules() {
        fun records(set: RecordSettings, contact: Boolean = false, incoming: Boolean = true, emergency: Boolean = false) =
            RecordRules.records("+15550100123", contact, incoming, emergency, set)
        val everyone = RecordSettings(RecordWhom.EVERYONE)
        assertFalse(records(RecordSettings()))
        assertTrue(records(everyone))
        assertFalse(records(everyone, emergency = true))
        assertFalse(records(everyone.copy(never = listOf("5550100123"))))
        assertFalse(records(everyone.copy(incoming = false)))
        assertTrue(records(everyone.copy(incoming = false), incoming = false))
        assertFalse(records(RecordSettings(RecordWhom.UNKNOWN), contact = true))
        assertTrue(records(RecordSettings(RecordWhom.CONTACTS), contact = true))
        assertTrue(records(RecordSettings(RecordWhom.CHOSEN, always = listOf("5550100123"))))
        assertFalse(records(RecordSettings(RecordWhom.NOBODY, always = listOf("5550100123"))))
    }

    @Test fun regexBlockMatchesPatternAndIgnoresInvalid() {
        val now = java.time.LocalDateTime.of(2026, 1, 1, 12, 0)
        val entry = BlockEntry("^\\+?1?800555\\d{4}$", Match.REGEX)
        assertTrue(entry.fits("+18005551234", now))
        assertTrue(entry.fits("800-555-9876", now))
        assertFalse(entry.fits("2125551234", now))
        val bad = BlockEntry("[invalid(", Match.REGEX)
        assertFalse(bad.fits("2125551234", now))
    }
}
