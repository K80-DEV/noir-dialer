package dev.k80.noir.dialer.agent

import android.telecom.Call
import dev.k80.noir.dialer.call.CallRoutes
import dev.k80.noir.dialer.call.Calls
import dev.k80.noir.dialer.call.LiveCall
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MusicHoldTest {
    private val held = AtomicInteger()
    private val ended = AtomicInteger()
    private val started = AtomicInteger()

    private fun call(id: Int, state: Int = Call.STATE_ACTIVE, sip: String? = null): LiveCall {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val empty = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, Call::class.java) as Call
        return LiveCall(id, empty, "+15550100123", "Sam", state, true, false, 0, true, false, false, false, sip = sip)
    }

    private fun hold(wish: MusicHold.Wish = MusicHold.Wish(true, false), play: suspend () -> Unit = { awaitCancellation() }) = MusicHold(object : MusicHold.Player {
        override suspend fun play(begun: () -> Unit) { begun(); started.incrementAndGet(); play() }
        override suspend fun end() { ended.incrementAndGet() }
    }, { wish }, { on -> Calls.audio.value = Calls.audio.value.copy(muted = on) }) { one ->
        held.incrementAndGet()
        // As the carrier does it: a moment later the line is on hold.
        assertTrue(Calls.audio.value.muted)
        Calls.all.value = listOf(one.copy(state = Call.STATE_HOLDING))
    }

    private fun until(what: () -> Boolean) = runBlocking { withTimeout(5_000) { while (!what()) kotlinx.coroutines.delay(5) } }

    @After fun clean() { Calls.all.value = emptyList(); Calls.audio.value = CallRoutes(); Calls.music.value = 0; Calls.musicPlays.value = false }

    @Test fun theLineStaysOpenWithMusicAndResumeBringsTheMicrophoneBack() {
        val call = call(1); Calls.all.value = listOf(call)
        val hold = hold()
        assertTrue(hold.toggle(call))
        until { started.get() == 1 && Calls.audio.value.muted }
        assertEquals(1, Calls.music.value)
        assertTrue(hold.toggle(call))
        until { ended.get() == 1 && !Calls.audio.value.muted }
        assertEquals(0, Calls.music.value)
        assertEquals(0, held.get())
    }

    @Test fun whoWasMutedBeforeStaysMuted() {
        val call = call(1); Calls.all.value = listOf(call); Calls.audio.value = CallRoutes(muted = true)
        val hold = hold()
        hold.toggle(call); until { started.get() == 1 }
        // At once again: the second one has to know what was before the first.
        hold.toggle(call); hold.toggle(call); until { started.get() == 2 }
        hold.toggle(call); until { ended.get() == 2 }
        assertTrue(Calls.audio.value.muted)
    }

    @Test fun ifTheMusicCannotPlayTheCallIsHeldTheUsualWay() {
        val call = call(1); Calls.all.value = listOf(call)
        assertTrue(hold { throw IOException("No helper") }.toggle(call))
        until { held.get() == 1 && Calls.music.value == 0 }
        until { !Calls.audio.value.muted }
    }

    @Test fun aSecondCallAndTheMicrophoneButtonEndTheMusic() {
        val call = call(1); Calls.all.value = listOf(call)
        val hold = hold()
        hold.toggle(call); until { started.get() == 1 }
        // One that only rings changes nothing.
        Calls.all.value = listOf(call, call(2, Call.STATE_RINGING)); Thread.sleep(50)
        assertEquals(1, Calls.music.value)
        Calls.all.value = listOf(call.copy(state = Call.STATE_HOLDING), call(2))
        until { Calls.music.value == 0 && !Calls.audio.value.muted }
        Calls.all.value = listOf(call)
        hold.toggle(call); until { started.get() == 2 && Calls.audio.value.muted }
        Thread.sleep(50)
        Calls.audio.value = CallRoutes(muted = false)
        until { Calls.music.value == 0 && ended.get() == 2 }
        assertFalse(Calls.audio.value.muted)
        assertEquals(0, held.get())
    }

    @Test fun otherLinesAreHeldTheUsualWay() {
        val call = call(1); Calls.all.value = listOf(call, call(2, Call.STATE_HOLDING))
        assertFalse(hold().toggle(call))
        Calls.all.value = listOf(call)
        assertFalse(hold(MusicHold.Wish(false, false)).toggle(call))
        assertFalse(hold().toggle(call(1, sip = "file")))
        assertFalse(hold().toggle(call(1, Call.STATE_DIALING)))
        assertEquals(0, Calls.music.value)
    }

    @Test fun theLineStaysOpenWithoutMusicIfWanted() {
        val call = call(1).copy(conference = true); Calls.all.value = listOf(call)
        val broken = hold(MusicHold.Wish(true, true)) { throw IOException("No helper") }
        assertTrue(broken.toggle(call)); until { started.get() == 1 && !Calls.musicPlays.value }
        Thread.sleep(50)
        assertEquals(1, Calls.music.value); assertTrue(Calls.audio.value.muted); assertEquals(0, held.get())
        broken.toggle(call); until { !Calls.audio.value.muted }
        val silent = hold(MusicHold.Wish(false, true))
        assertTrue(silent.toggle(call)); until { Calls.audio.value.muted }
        assertEquals(1, started.get())
        silent.toggle(call); until { !Calls.audio.value.muted }
    }

    @Test fun theMusicIsSofterAndKeepsItsShape() {
        val loud = byteArrayOf(0xE8.toByte(), 0x03, 0x18, 0xFC.toByte())
        val soft = HoldMusic.softer(loud)
        fun at(index: Int) = (soft[index + 1].toInt() shl 8) or (soft[index].toInt() and 0xFF)
        assertEquals(450, at(0)); assertEquals(-450, at(2))
    }
}
