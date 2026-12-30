package dev.k80.noir.dialer.helper

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.ParcelFileDescriptor
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin

/** Tries during a real call what this phone allows. Everything stays in memory, and the report has no numbers or names in it. */
class SoundTest(private val context: Context, private val access: SoundAccess) {
    enum class Step(val text: Int, val seconds: Int) { QUIET(R.string.step_quiet, 3), YOU(R.string.step_you, 5), OTHER(R.string.step_other, 5), SPEAK(R.string.step_speak, 0), ANSWER(R.string.step_answer, 5), REPEAT(R.string.step_repeat, 0) }

    class Voice(val samples: ByteArray, val rate: Int, val tone: Boolean)

    /** Checks Shizuku/Shevery binder access and audio state without requiring an active call. */
    fun quickCheck(): String {
        val lines = mutableListOf("NOIR Dialer Helper ${BuildConfig.VERSION_NAME}", "phone=${Build.MODEL}")
        val sound = access.connect() ?: return (lines + "access=no").joinToString("\n")
        lines += "access=ok"
        lines += runCatching { sound.look() }.getOrElse { "look=${it.message}" }
        return lines.joinToString("\n")
    }

    /** [show] gets the step that begins. Answers the report. */
    fun run(show: (Step?) -> Unit, audioOnly: Boolean = false): String {
        val lines = mutableListOf("NOIR Dialer Helper ${BuildConfig.VERSION_NAME}", "phone=${Build.MODEL}")
        val sound = access.connect() ?: return (lines + "access=no").joinToString("\n")
        lines += runCatching { sound.look() }.getOrElse { "look=${it.message}" }
        // An unknown mode is no reason to stop, only a phone that says it is not in a call.
        if (lines.joinToString("\n").lineSequence().any { it.startsWith("mode=") && it.drop(5).toIntOrNull().let { mode -> mode != null && mode != 2 && mode != 3 } }) return (lines + "call=no").joinToString("\n")
        val internet = lines.joinToString("\n").lineSequence().any { it == "mode=3" }
        lines += "recording=" + when {
            audioOnly -> "skipped"
            internet -> "not tested in internet calls"
            else -> hear(sound, show)
        }
        show(Step.SPEAK)
        val voice = voice()
        lines += "voice=" + if (voice.tone) "tone" else "speech"
        val spoken = hearing(sound, 0) { speak(sound, voice).ifEmpty { "sent" } }
        lines += "speaking=" + spoken.first
        // The agent must hear the caller but not itself.
        lines += "own voice=" + (spoken.second?.let { VoiceCheck.loudness(it).toInt() } ?: spoken.third)
        if (spoken.first == "sent") {
            show(Step.ANSWER)
            val answer = hearing(sound, Step.ANSWER.seconds) { "" }
            lines += "answer=" + (answer.second?.let { VoiceCheck.loudness(it).toInt() } ?: answer.third)
            answer.second?.let {
                show(Step.REPEAT)
                val back = ByteBuffer.allocate(it.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply { asShortBuffer().put(it) }.array()
                lines += "repeated=" + speak(sound, Voice(back, RATE, false)).ifEmpty { "sent" }
            }
        }
        show(null)
        return lines.joinToString("\n")
    }

    private fun hear(sound: ICallSound, show: (Step?) -> Unit): String {
        val parts = mutableListOf<ShortArray>()
        val (from, to) = ParcelFileDescriptor.createPipe()
        val problem = runCatching { sound.listen(to, MediaRecorder.AudioSource.VOICE_CALL, RATE) }.getOrElse { it.message ?: "?" }
        runCatching { to.close() }
        if (problem.isNotEmpty()) { from.close(); return problem }
        return try {
            ParcelFileDescriptor.AutoCloseInputStream(from).use { input ->
                for (step in listOf(Step.QUIET, Step.YOU, Step.OTHER)) {
                    show(step)
                    val part = ByteArray(RATE * 2 * step.seconds)
                    var count = 0
                    // The sound comes as fast as it is spoken, so reading it is also the clock.
                    while (count < part.size) { val more = input.read(part, count, part.size - count); if (more < 0) error("The sound stopped."); count += more }
                    val samples = ShortArray(part.size / 2)
                    ByteBuffer.wrap(part).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
                    // People need a moment to react to the new line on the screen.
                    parts += samples.copyOfRange(RATE, samples.size)
                }
            }
            VoiceCheck.check(parts[0], parts[1], parts[2], RATE).name + " loudness=" + parts.joinToString("/") { VoiceCheck.loudness(it).toInt().toString() }
        } catch (wrong: Exception) {
            wrong.message ?: "?"
        } finally {
            runCatching { sound.stopListening() }
        }
    }

    /** Listens to the other side alone while [act] runs, and then for [seconds] more. Answers what act said, the sound, and what went wrong. */
    private fun <T> hearing(sound: ICallSound, seconds: Int, act: () -> T): Triple<T, ShortArray?, String> {
        val (from, to) = ParcelFileDescriptor.createPipe()
        val problem = runCatching { sound.listen(to, MediaRecorder.AudioSource.VOICE_DOWNLINK, RATE) }.getOrElse { it.message ?: "?" }
        runCatching { to.close() }
        if (problem.isNotEmpty()) { from.close(); return Triple(act(), null, problem) }
        val heard = CompletableFuture<ByteArray>()
        thread(name = "hearing") { heard.complete(runCatching { ParcelFileDescriptor.AutoCloseInputStream(from).use { it.readBytes() } }.getOrDefault(ByteArray(0))) }
        val said = act()
        Thread.sleep(seconds * 1_000L)
        runCatching { sound.stopListening() }
        val data = runCatching { heard.get(4, TimeUnit.SECONDS) }.getOrDefault(ByteArray(0))
        if (data.size < 2) return Triple(said, null, "nothing arrived")
        return Triple(said, ShortArray(data.size / 2).also { ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }, "")
    }

    private fun speak(sound: ICallSound, voice: Voice): String {
        val (from, to) = ParcelFileDescriptor.createPipe()
        val writer = thread(name = "voice") { runCatching { ParcelFileDescriptor.AutoCloseOutputStream(to).use { it.write(voice.samples) } } }
        val answer = CompletableFuture<String>()
        thread(name = "speaking") { answer.complete(runCatching { sound.speak(from, voice.rate) }.getOrElse { it.message ?: "?" }) }
        return try {
            answer.get(voice.samples.size / 2L / voice.rate + 10, TimeUnit.SECONDS)
        } catch (_: java.util.concurrent.TimeoutException) {
            "no answer"
        } finally {
            runCatching { from.close() }
            writer.join(1_000)
        }
    }

    /** The sentence in the phone's own voice. Without one, three tones. */
    private fun voice(): Voice {
        val file = File(context.cacheDir, "voice.wav")
        val done = CompletableFuture<Boolean>()
        val ready = CompletableFuture<Boolean>()
        val engine = TextToSpeech(context) { ready.complete(it == TextToSpeech.SUCCESS) }
        try {
            if (runCatching { ready.get(6, TimeUnit.SECONDS) }.getOrDefault(false)) {
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) = Unit
                    override fun onDone(id: String?) { done.complete(true) }
                    @Deprecated("Needed by the class") override fun onError(id: String?) { done.complete(false) }
                })
                engine.synthesizeToFile(context.getString(R.string.sentence), null, file, "voice")
                if (runCatching { done.get(15, TimeUnit.SECONDS) }.getOrDefault(false)) wav(file.readBytes())?.let { return it }
            }
        } finally {
            engine.shutdown()
            file.delete()
        }
        return Voice(tones(), RATE, true)
    }

    companion object {
        const val RATE = 16_000

        /** Mono sound with 16 bits, or null for anything else. */
        fun wav(data: ByteArray): Voice? {
            if (data.size < 44 || String(data, 0, 4) != "RIFF") return null
            val all = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            var at = 12
            var rate = 0
            while (at + 8 <= data.size) {
                val name = String(data, at, 4)
                val size = all.getInt(at + 4)
                val from = at + 8
                if (name == "fmt " && from + 16 <= data.size) {
                    if (all.getShort(from).toInt() != 1 || all.getShort(from + 2).toInt() != 1 || all.getShort(from + 14).toInt() != 16) return null
                    rate = all.getInt(from + 4)
                }
                // Some voices write the length only roughly, so the file's end counts too.
                if (name == "data") return if (rate in 8_000..48_000) Voice(data.copyOfRange(from, if (size <= 0 || from + size.toLong() > data.size) data.size else from + size), rate, false) else null
                if (size < 0) return null
                at = from + size + size % 2
            }
            return null
        }

        fun tones(): ByteArray = ByteBuffer.allocate(RATE * 3 * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            for (i in 0 until RATE * 3) putShort(if (i % RATE < RATE * 6 / 10) (9_000 * sin(2 * PI * 600 * i / RATE)).toInt().toShort() else 0)
        }.array()
    }
}
