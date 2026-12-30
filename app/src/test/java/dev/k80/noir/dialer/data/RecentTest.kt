package dev.k80.noir.dialer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RecentTest {
    private fun call(id: Long, number: String, name: String = "") = LoggedCall(id, number, name, 1, id, 0, "")

    @Test fun eachNumberIsLookedUpOnceAndTheListIsKept() {
        val asked = mutableListOf<String>()
        val recent = Recent({ listOf(call(3, "1"), call(2, "1"), call(1, "2"), call(0, "3", "Kim")) }) { asked += it; if (it == "1") "Robin" else null }
        assertNull(recent.last)
        val rows = recent.read()
        assertEquals(listOf("Robin", "Robin", "2", "Kim"), rows.map { it.second })
        assertEquals(listOf("1", "2"), asked)
        assertEquals(rows, recent.last)
    }
}
