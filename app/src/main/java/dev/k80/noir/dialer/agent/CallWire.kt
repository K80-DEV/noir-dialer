package dev.k80.noir.dialer.agent

import android.os.ParcelFileDescriptor
import dev.k80.noir.dialer.link.IPhoneHelper
import dev.k80.noir.dialer.record.HelperLink
import dev.k80.noir.talk.INoirTalk
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The real line: the helper brings the caller's sound and speaks into the call, NOIR turns sound into words and back. */
class CallWire(
    private val noir: NoirLink, private val talk: INoirTalk, private val link: HelperLink, private val helper: IPhoneHelper,
    private val tape: AgentTape?, private val pauseMillis: Int, private val kept: VoiceCache, private val sounds: (WaitSound) -> ByteArray, private val onFetch: suspend (Facts) -> Boolean,
) : Wire {
    private val sentences = Channel<ByteArray>(Channel.UNLIMITED)
    private var input: InputStream? = null
    @Volatile private var speaking = 0
    @Volatile private var voiceOut: ParcelFileDescriptor? = null

    suspend fun open() {
        val (from, to) = ParcelFileDescriptor.createPipe()
        val problem = link.wait { to.use { helper.listen(it, SpeechCutter.RATE) } }
        if (problem.isNotEmpty()) { from.close(); throw IOException(problem) }
        val sound = ParcelFileDescriptor.AutoCloseInputStream(from).also { input = it }
        thread(name = "caller") {
            val cutter = SpeechCutter(pauseMillis)
            runCatching {
                while (true) {
                    val part = ByteArray(SpeechCutter.PART)
                    if (!whole(sound, part)) break
                    tape?.caller(part)
                    cutter.add(part)?.let(sentences::trySend)
                    speaking = cutter.spokenMillis
                }
            }
            speaking = 0
            sentences.close()
        }
    }

    private fun whole(from: InputStream, part: ByteArray): Boolean {
        var count = 0
        while (count < part.size) { val more = from.read(part, count, part.size - count); if (more < 0) return false; count += more }
        return true
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun goesOn() = speaking >= GOES_ON || !sentences.isEmpty

    override suspend fun hear(millis: Long): String? {
        while (true) {
            val next = withTimeoutOrNull(millis) { sentences.receiveCatching() }
            if (next == null) { if (speaking > 0) continue else return null }
            val first = next.getOrNull() ?: throw IOException("The sound of the call ended.")
            // What was said while the last sentence was being understood belongs together.
            val buffer = ByteArrayOutputStream(first.size)
            buffer.write(first)
            while (true) {
                val more = sentences.tryReceive().getOrNull() ?: break
                buffer.write(more)
            }
            return noir.hear(talk, buffer.toByteArray().takeLast(MOST))
        }
    }

    private fun ByteArray.takeLast(most: Int) = if (size <= most) this else copyOfRange(size - most, size)

    override suspend fun say(text: String) {
        kept.open(text)?.let { return speak(NoirLink.Voice(it)) }
        val copy = if (kept.keeps(text)) VoiceCache.Copy() else null
        val voice = noir.say(talk, text)
        speak(voice, copy) { if (voice.complete()) copy?.let { kept.keep(text, it.bytes()) } }
    }

    override suspend fun play(sound: WaitSound) {
        val rate = WaitSound.RATE
        try {
            speak(NoirLink.Voice((byteArrayOf(rate.toByte(), (rate shr 8).toByte(), 0, 0) + sounds(sound)).inputStream()))
        } catch (over: CancellationException) {
            // The answer is there, so the sound stops at once.
            withContext(NonCancellable) { withTimeoutOrNull(2_000) { runCatching { link.wait { helper.stopSpeaking() } } } }
            tape?.hush()
            throw over
        }
    }

    /** [onAll] is called if all of it was read, which it is not if the caller interrupts. */
    private suspend fun speak(voice: NoirLink.Voice, copy: VoiceCache.Copy? = null, onAll: () -> Unit = {}): Unit = coroutineScope {
        voice.sound.use { sound ->
            val head = ByteArray(4)
            if (!withContext(Dispatchers.IO) { runInterruptible { whole(sound, head) } }) throw IOException(voice.problem.ifEmpty { "No voice" })
            val rate = head.foldIndexed(0) { i, all, byte -> all or ((byte.toInt() and 0xFF) shl (8 * i)) }
            copy?.add(head)
            if (rate !in 8_000..48_000) throw IOException("No voice")
            val (from, to) = ParcelFileDescriptor.createPipe()
            voiceOut = to
            val spoken = async { link.wait { from.use { helper.speak(it, rate) } } }
            thread(name = "voice out") {
                var all = false
                ParcelFileDescriptor.AutoCloseOutputStream(to).use { out ->
                    val part = ByteArray(rate / 10 * 2)
                    // Closed by the other side if the caller interrupts. Then there is nothing left to do.
                    runCatching {
                        while (true) {
                            val some = fill(sound, part)
                            if (some == 0) { all = true; break }
                            copy?.add(part, some)
                            tape?.agent(AgentTape.convert(part.copyOf(some), rate))
                            out.write(part, 0, some)
                        }
                    }
                }
                if (all) onAll()
            }
            var interrupted = false
            while (!spoken.isCompleted) {
                if (speaking >= INTERRUPT) { interrupted = true; break }
                delay(50)
            }
            if (interrupted) {
                link.wait { helper.stopSpeaking() }
                tape?.hush()
                runCatching { voiceOut?.close() }
                voiceOut = null
                sound.close()
                withTimeoutOrNull(2_000) { spoken.await() }
                spoken.cancel()
            } else {
                voiceOut = null
                val problem = spoken.await()
                if (problem.isNotEmpty()) throw IOException(problem)
            }
        }
    }

    private fun fill(from: InputStream, part: ByteArray): Int {
        var count = 0
        while (count < part.size) { val more = from.read(part, count, part.size - count); if (more < 0) break; count += more }
        return count - count % 2
    }

    override suspend fun fetch(facts: Facts): Boolean = onFetch(facts).also {
        // The user or the next sentence does not talk over an old one.
        runCatching { link.wait { helper.stopSpeaking() } }
        while (sentences.tryReceive().isSuccess) Unit
    }

    suspend fun close() {
        withTimeoutOrNull(3_000) { runCatching { link.wait { helper.stopSpeaking(); helper.stopListening() } } }
        runCatching { voiceOut?.close() }
        voiceOut = null
        runCatching { input?.close() }
    }

    private companion object {
        /** A short "yes" does not stop the agent. */
        const val INTERRUPT = 600
        /** Longer than a cough or a click. */
        const val GOES_ON = 200
        const val MOST = 60 * SpeechCutter.RATE * 2
    }
}
