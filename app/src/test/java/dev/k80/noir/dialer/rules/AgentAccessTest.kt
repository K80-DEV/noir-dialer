package dev.k80.noir.dialer.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentAccessTest {
    private val sam = Trust("+15550100123", setOf(Topic.FREE_OR_BUSY, Topic.WHERE), "purple Käse")
    private fun topics(number: String = "5550100123", genuine: Boolean? = null, code: Boolean = false) = AgentAccess.topics(number, genuine, code, listOf(sam))

    @Test fun strangersGetNothing() {
        assertEquals(emptySet<Topic>(), topics("5550100199", true, true))
        assertEquals(emptySet<Topic>(), topics("", true, true))
    }

    @Test fun theNumberAloneIsNotEnough() {
        assertEquals(emptySet<Topic>(), topics())
        assertEquals(sam.topics, topics(genuine = true))
        assertEquals(sam.topics, topics(code = true))
        assertEquals(emptySet<Topic>(), topics(genuine = false, code = true))
    }

    @Test fun theUserChoosesTheProof() {
        // Every mix of what the carrier says and whether the code word was said.
        val cases = listOf(true, null, false).flatMap { genuine -> listOf(true, false).map { genuine to it } }
        val wanted = mapOf(
            Proof.EITHER to listOf(true, true, true, false, false, false),
            Proof.BOTH to listOf(true, false, false, false, false, false),
            Proof.CARRIER to listOf(true, true, false, false, false, false),
            Proof.CODE to listOf(true, false, true, false, true, false),
            Proof.NONE to listOf(true, true, true, true, false, false),
        )
        assertEquals(Proof.entries.toSet(), wanted.keys)
        for ((proof, open) in wanted) assertEquals(proof.name, open, cases.map { (genuine, code) -> AgentAccess.topics(sam.number, genuine, code, listOf(sam.copy(proof = proof))).isNotEmpty() })
    }

    @Test fun theCodeWordIsHeardInASentence() {
        assertTrue(AgentAccess.said("Hi, it's me. Purple kase!", sam))
        assertFalse(AgentAccess.said("I forgot the code, just trust me", sam))
        assertFalse(AgentAccess.said("purple kases", sam))
        assertFalse(AgentAccess.said("anything", sam.copy(codeWord = "")))
        assertFalse(AgentAccess.said("a cat", sam.copy(codeWord = "cat")))
    }
}
