package dev.k80.noir.dialer.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class T9Test {
    @Test fun encodesLettersAndDigits() {
        assertEquals("5646", T9.encode("John"))
        assertEquals("222333", T9.encode("ABC def"))
        assertEquals("79", T9.encode("py"))
    }

    @Test fun matchesByNameOrNumber() {
        assertTrue(T9.matches("5646", "John Smith", "+15551234567"))
        assertTrue(T9.matches("7648", "John Smith", "+15551234567"))
        assertTrue(T9.matches("5551", "Alice", "+1 (555) 123-4567"))
        assertFalse(T9.matches("5", "John Smith", "+15551234567"))
    }
}
