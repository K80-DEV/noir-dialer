package dev.k80.noir.dialer.agent

import dev.k80.noir.dialer.data.Talk
import dev.k80.noir.dialer.link.SoundFile
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.ZoneOffset
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TapeTest {
    private fun sound(vararg all: Int) = ByteArray(all.size * 2) { (all[it / 2] shr (8 * (it % 2))).toByte() }

    private class Memory : SoundFile {
        val all = ByteArrayOutputStream()
        var closed = 0
        override fun write(data: ByteArray, count: Int) { all.write(data, 0, count) }
        override fun close() { closed++ }
    }

    @Test fun bothVoicesAreOnTheTape() {
        val file = Memory()
        val tape = AgentTape(file)
        tape.caller(sound(1, 1, 1))
        tape.agent(sound(10, 20))
        tape.agent(sound(30, 40, 50))
        tape.caller(sound(1, 1, 1))
        tape.caller(sound(1, 1, 1))
        tape.agent(sound(60, 70))
        tape.hush()
        tape.caller(sound(1))
        tape.close(); tape.close()
        tape.caller(sound(9))
        assertArrayEquals(sound(1, 1, 1, 11, 21, 31, 41, 51, 1, 1), file.all.toByteArray())
        assertEquals(1, file.closed)
    }

    @Test fun aFullDiskOnlyEndsTheTape() {
        val tape = AgentTape(object : SoundFile { override fun write(data: ByteArray, count: Int) = throw IOException("full"); override fun close() = Unit })
        repeat(3) { tape.caller(sound(1)) }
        assertEquals(0, tape.millis)
    }

    @Test fun ratesAreConverted() {
        assertEquals(16_000 / 10 * 2, AgentTape.convert(ByteArray(24_000 / 10 * 2), 24_000).size)
        assertArrayEquals(sound(0, 50, 100, 100), AgentTape.convert(sound(0, 100), 8_000))
    }

    @Test fun theTableIsSafeToOpen() {
        val talk = Talk(1, "+15550100123", "x", 0, Role.SCREEN, Ending.NOT_ME, Facts("=1+1", "A \"B\", C", "", "Sam", "-5"), "a\nb", "")
        val lines = TalkExport.csv(listOf(talk), ZoneOffset.UTC)
        assertTrue(lines, lines.endsWith("1970-01-01T00:00:00Z,+15550100123,'=1+1,\"A \"\"B\"\", C\",Sam,,'-5,not_me,\"a\nb\",\r\n"))
    }
}
