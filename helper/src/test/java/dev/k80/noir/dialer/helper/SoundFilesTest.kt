package dev.k80.noir.dialer.helper

import dev.k80.noir.dialer.link.*
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class SoundFilesTest {
    @Test fun aWavFileIsCompleteAfterEveryPart() {
        val file = File.createTempFile("sound", ".wav")
        try {
            RandomAccessFile(file, "rw").use { open ->
                val wav = WavFile(open.fd, 16_000)
                for (part in 1..3) {
                    wav.write(ByteArray(3200) { part.toByte() }, 3200)
                    val data = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
                    assertEquals(44 + part * 3200, data.capacity())
                    assertEquals(part * 3200, data.getInt(40))
                    assertEquals(data.capacity() - 8, data.getInt(4))
                    assertEquals(part.toByte(), data.get(data.capacity() - 1))
                }
                wav.close()
            }
        } finally {
            file.delete()
        }
    }

    @Test fun twoVoicesAreAdded() {
        fun bytes(vararg all: Int) = ByteBuffer.allocate(all.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply { all.forEach { putShort(it.toShort()) } }.array()
        val first = bytes(100, -200, 30_000, 7)
        mix(first, bytes(50, 50, 30_000, 9), 6)
        assertArrayEquals(bytes(150, -150, 32_767, 7), first)
    }

    @Test fun louderNeverWrapsAround() {
        val data = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN).putShort(100).putShort(30_000).putShort(-30_000).array()
        louder(data, 6, 20)
        val out = ShortArray(3).also { ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
        assertArrayEquals(shortArrayOf(1000, 32767, -32768), out)
    }

    @Test fun theCheckNoticesAMissingVoice() {
        val quiet = ShortArray(16_000) { (it % 7 - 3).toShort() }
        val voice = ShortArray(16_000) { (4000 * sin(it / 9.0)).toInt().toShort() }
        assertEquals(VoiceCheck.Result.BOTH, VoiceCheck.check(quiet, voice, voice, 16_000))
        assertEquals(VoiceCheck.Result.ONLY_YOU, VoiceCheck.check(quiet, voice, quiet, 16_000))
        assertEquals(VoiceCheck.Result.ONLY_OTHER, VoiceCheck.check(quiet, quiet, voice, 16_000))
        assertEquals(VoiceCheck.Result.SILENT, VoiceCheck.check(quiet, quiet, quiet, 16_000))
    }

    @Test fun theVoiceIsReadFromItsFile() {
        val samples = ByteArray(3200) { it.toByte() }
        val file = WavFile.header(24_000, samples.size.toLong()).array() + samples
        val voice = SoundTest.wav(file)!!
        assertEquals(24_000, voice.rate)
        assertArrayEquals(samples, voice.samples)
        // An unfinished header, another kind of file, two channels.
        assertArrayEquals(samples, SoundTest.wav(file.clone().also { for (i in 40..43) it[i] = 0 })!!.samples)
        assertEquals(null, SoundTest.wav(ByteArray(100)))
        assertEquals(null, SoundTest.wav(file.clone().also { it[22] = 2 }))
        assertEquals(SoundTest.RATE * 6, SoundTest.tones().size)
    }
}
