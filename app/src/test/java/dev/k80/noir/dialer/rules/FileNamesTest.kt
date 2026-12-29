package dev.k80.noir.dialer.rules

import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FileNamesTest {
    private fun read(name: String) = FileNames.read(name, ZoneOffset.UTC)
    private val at = LocalDateTime.of(2026, 3, 4, 15, 16, 17).toInstant(ZoneOffset.UTC).toEpochMilli()

    @Test fun usualNamesAreUnderstood() {
        assertEquals(FileNames.Found("+15550100123", at, true), read("2026-03-04_15-16-17_incoming_+15550100123.m4a"))
        assertEquals(FileNames.Found("5550100123", at, false), read("(555) 010-0123 [out] 20260304151617.ogg"))
        assertEquals(FileNames.Found("", at, null), read("Sam 20260304_151617.wav"))
    }

    @Test fun nothingIsMadeUp() {
        assertEquals(FileNames.Found("", null, null), read("Recording 12.mp3"))
        assertNull(read("20261399_151617.mp3").at)
    }

    @Test fun onlyOldPlainRecordingsGo() {
        val day = 86_400_000L
        val items = listOf(Cleanup.Item(1, 0, false), Cleanup.Item(2, 0, true), Cleanup.Item(3, 95 * day, false))
        assertEquals(listOf(1L), Cleanup.old(items, 30, 100 * day))
        assertEquals(emptyList<Long>(), Cleanup.old(items, 0, 100 * day))
    }
}
