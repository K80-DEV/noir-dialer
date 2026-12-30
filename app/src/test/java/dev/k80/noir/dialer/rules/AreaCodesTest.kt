package dev.k80.noir.dialer.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AreaCodesTest {
    @Test fun resolvesUsAndTollFreeNumbers() {
        assertEquals("Dallas, TX", AreaCodes.lookup("+1 (214) 555-0199"))
        assertEquals("Denton / Wichita Falls, TX", AreaCodes.lookup("940-555-0100"))
        assertEquals("Toll-free", AreaCodes.lookup("1-800-555-0123"))
        assertNull(AreaCodes.lookup("+442079460958"))
        assertNull(AreaCodes.lookup("12345"))
    }
}
