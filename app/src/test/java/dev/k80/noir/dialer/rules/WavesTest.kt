package dev.k80.noir.dialer.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WavesTest {
    private val now = 100 * 86_400_000L
    private val all = SuspectSettings(neighbours = true, waves = true, own = listOf("(555) 010-0123"))
    private fun hoursAgo(hours: Int, number: String, talked: Boolean = false, known: Boolean = false) = Past(number, now - hours * 3_600_000L, talked, known)
    private fun ask(number: String, past: List<Past> = emptyList(), settings: SuspectSettings = all, contact: Boolean = false) = Waves.suspicion(Caller(number, contact = contact), past, settings, now)
    private val wave = listOf(hoursAgo(5, "+15550201111"), hoursAgo(30, "+15550202222"), hoursAgo(90, "+15550203333"))

    @Test fun numbersThatLookLikeOnesOwnAreSuspects() {
        assertEquals(Suspicion.NEIGHBOUR, ask("+15550109876"))
        assertNull(ask("+15550209876"))
        assertNull(ask("+15550109876", contact = true))
        assertNull(ask("+15550109876", listOf(hoursAgo(500, "+15550109876", talked = true))))
    }

    @Test fun aWaveIsSeenAtItsFourthNumber() {
        assertEquals(Suspicion.WAVE, ask("+15550204444", wave))
        assertNull(ask("+15550204444", wave.take(2)))
        assertNull("the same number three times is one caller", ask("+15550204444", List(3) { hoursAgo(it + 1, "+15550201111") }))
        assertNull("too long ago", ask("+15550204444", wave.map { it.copy(at = 0) }))
        assertNull("the user talks to somebody there", ask("+15550204444", wave + hoursAgo(9, "+15550205555", talked = true)))
    }

    @Test fun peopleTryAgain() {
        val twice = SuspectSettings(twice = true)
        assertEquals(Suspicion.UNKNOWN, ask("+15550777777", settings = twice))
        val again = Past("+15550777777", now - 60_000, false, false)
        assertNull(ask("+15550777777", listOf(again), twice))
        assertNull(ask("+15550204444", wave + again.copy(number = "+15550204444")))
        assertEquals(Suspicion.UNKNOWN, ask("+15550777777", listOf(again.copy(at = now - 3_600_000)), twice))
    }

    @Test fun helpAndShortNumbersAlwaysRing() {
        assertNull(Waves.suspicion(Caller("+15550109876", emergencyCallback = true), wave, all.copy(twice = true), now))
        assertNull(ask("22000", settings = all.copy(twice = true)))
        assertNull(ask("+15550109876", settings = SuspectSettings()))
    }
}
