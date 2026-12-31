package dev.k80.noir.dialer.agent

import android.content.Context
import android.os.ParcelFileDescriptor
import android.telecom.Call
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.call.Calls
import dev.k80.noir.dialer.call.LiveCall
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.link.IPhoneHelper
import dev.k80.noir.dialer.record.HelperLink
import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Hold with the line open: the microphone is off, but the user still hears the other person, and a recording goes on.
 * Once the carrier holds a call, nothing from this phone reaches the other side. On an open line the helper can play
 * music into the call, just as the agent speaks. The user does not hear the music.
 */
class MusicHold internal constructor(private val player: Player, private val wish: (LiveCall) -> Wish, private val mute: (Boolean) -> Unit, private val reallyHold: (LiveCall) -> Unit) {
    /** [music] for the other person, and whether the line should stay open even without it. */
    data class Wish(val music: Boolean, val open: Boolean)

    interface Player {
        /** Plays until cancelled, and calls [begun] once the way into the call is open. Throws if it cannot. */
        suspend fun play(begun: () -> Unit)
        /** Silent at once, whether or not anything was playing. */
        suspend fun end()
    }

    constructor(context: Context) : this(
        HelperPlayer(context),
        { PhoneApp.of(context).run { if (agent.handles(it.id)) Wish(false, false) else Wish(settings.on(Settings.HOLD_MUSIC_ON_HOLD, true) && HoldMusic.hasTrack(context), settings.on(Settings.HOLD_OPEN, true)) } },
        { Calls.mute(it) }, { it.call.hold() },
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    /** The button for hold and resume. False if this call has to be held the usual way. */
    @Synchronized
    fun toggle(call: LiveCall): Boolean {
        if (Calls.music.value == call.id) { stop(); return true }
        // With a second call the line has to change over, and only the carrier can do that.
        if (call.state != Call.STATE_ACTIVE || call.sip != null || call.emergency || !call.canHold || others(Calls.all.value, call.id)) return false
        val wish = wish(call)
        if (!wish.music && !wish.open) return false
        val old = job
        Calls.music.value = call.id
        job = scope.launch { old?.join(); hold(call, wish) }
        return true
    }

    @Synchronized
    fun stop() {
        Calls.music.value = 0
        job?.cancel()
    }

    private fun others(all: List<LiveCall>, id: Int) = all.any { it.id != id && !it.over && !it.ringing }

    private suspend fun hold(call: LiveCall, wish: Wish) {
        val me = coroutineContext.job
        val before = Calls.audio.value.muted
        var after = before
        try {
            mute(true)
            val failed = coroutineScope {
                val end = CompletableDeferred<Boolean>()
                launch { if (over(call.id)) after = false; end.complete(false) }
                launch {
                    try { if (wish.music) player.play { Calls.musicPlays.value = true } } catch (over: CancellationException) { throw over } catch (_: Exception) { }
                    Calls.musicPlays.value = false
                    if (!wish.open) end.complete(true)
                }
                end.await().also { coroutineContext.cancelChildren() }
            }
            if (failed) {
                reallyHold(call)
                // Until the line is really on hold, the other person must not hear the room.
                if (withTimeoutOrNull(5_000) { Calls.all.first { !active(it, call.id) } } == null) after = true
            }
        } finally {
            withContext(NonCancellable) {
                if (wish.music) withTimeoutOrNull(3_000) { runCatching { player.end() } }
                mute(after)
                // A new hold right after this one has to see what the user really had.
                withTimeoutOrNull(1_000) { Calls.audio.first { it.muted == after } }
                synchronized(this@MusicHold) { if (job === me) Calls.musicPlays.value = false; if (job === me && Calls.music.value == call.id) Calls.music.value = 0 }
            }
        }
    }

    private fun active(all: List<LiveCall>, id: Int) = all.any { it.id == id && it.state == Call.STATE_ACTIVE }

    /** Waits until the call is no longer the only one on the line, or the user switches the microphone on. True for the second. */
    private suspend fun over(id: Int): Boolean {
        var muted = false
        var spoken = false
        combine(Calls.all, Calls.audio) { all, audio -> all to audio.muted }.first { (all, now) ->
            spoken = muted && !now
            muted = muted || now
            spoken || !active(all, id) || others(all, id)
        }
        return spoken
    }
}

/** The user's own music, over the helper into the call. [first] is said before it, as 16-bit mono of [SpeechCutter.RATE] Hz. */
internal class HelperPlayer(private val context: Context, private val first: ByteArray? = null) : MusicHold.Player {
    private val link = HelperLink(context)
    private val writing = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var helper: IPhoneHelper? = null

    override suspend fun play(begun: () -> Unit) {
        val ear = link.connect(5_000) ?: throw IOException("No helper")
        helper = ear
        if ((withTimeoutOrNull(3_000) { link.wait { ear.version() } } ?: 0) < 3) throw IOException("The helper is too old.")
        // The path into the call opens a moment after the call itself.
        val open = withTimeoutOrNull(9_000) { while (!link.wait { ear.canTalk() }) delay(300); true }
        if (open != true) throw IOException("No way into the call")
        begun()
        val (from, to) = ParcelFileDescriptor.createPipe()
        // Not a child: it may hang in the pipe until the helper closes its end.
        val music = writing.launch { ParcelFileDescriptor.AutoCloseOutputStream(to).use { out -> runCatching { first?.let(out::write); HoldMusic.stream(context) { out.write(it) } } } }
        try {
            throw IOException(link.wait { from.use { ear.speak(it, SpeechCutter.RATE) } }.ifEmpty { "The music ended." })
        } finally {
            music.cancel()
        }
    }

    override suspend fun end() {
        try {
            helper?.let { ear -> link.wait { ear.stopSpeaking() } }
        } finally {
            helper = null
            link.release()
        }
    }
}
