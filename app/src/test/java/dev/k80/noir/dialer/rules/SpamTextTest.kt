package dev.k80.noir.dialer.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpamTextTest {
    @Test fun listsOfManyKindsAreRead() {
        assertEquals("+15550100123", SpamText.number("+1 555 010 0123", ""))
        assertEquals("+15550100123", SpamText.number("5550100123,2026-12-22 09:08:00,2026-12-21 14:00:00,Springfield,Ohio,330,Warranty,Y", "+1"))
        assertEquals("+15550100123", SpamText.number("2026-12-22 09:08;\"1-555-010-0123\";spam", "1"))
        assertEquals("+49305550123", SpamText.number("030 5550123", "+49"))
        assertEquals("0305550123", SpamText.number("0305550123", ""))
    }

    @Test fun otherLinesAreLeftOut() {
        for (line in listOf("", "# 5550100123", "Company_Phone_Number,Created_Date", "2026-12-22,2026-12-23", "22.12.2026;x", "330,44101", "<html>")) assertNull(line, SpamText.number(line, "+1"))
    }

    @Test fun reportsAreCounted() {
        val found = mutableMapOf<String, Int>()
        SpamText.count(sequenceOf("5550100123", "(555) 010-0123", "5550100199", "5550100177"), "+1", found, 2)
        assertEquals(mapOf("+15550100123" to 2, "+15550100199" to 1), found)
    }
}
