package dev.k80.noir.dialer.helper

import dev.k80.noir.dialer.link.mix
import android.annotation.SuppressLint
import android.app.Application
import android.app.Instrumentation
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/** Started by Shizuku or Shevery with the rights of the shell. It handles the sound of calls and nothing else. */
@Keep
@SuppressLint("MissingPermission", "PrivateApi", "DiscouragedPrivateApi", "BlockedPrivateApi", "SoonBlockedPrivateApi")
class CallSoundService : ICallSound.Stub() {
    /** Android checks that the name of the app fits its user, and here the user is the shell. */
    private class Shell(base: Context) : ContextWrapper(base) {
        override fun getPackageName() = NAME
        override fun getOpPackageName() = NAME
        override fun getApplicationContext(): Context = this
        @RequiresApi(31)
        override fun getAttributionSource(): AttributionSource = AttributionSource.Builder(Process.myUid()).setPackageName(NAME).build()
    }

    private val shell: Context by lazy {
        val kind = Class.forName("android.app.ActivityThread")
        val thread = checkNotNull(kind.getMethod("currentActivityThread").invoke(null) ?: kind.getMethod("systemMain").invoke(null))
        val made = Shell(kind.getMethod("getSystemContext").invoke(thread) as Context)
        // Sound that is played without a context of its own goes by the name of the process.
        named = runCatching {
            val app = Instrumentation.newApplication(Application::class.java, made)
            kind.getDeclaredField("mInitialApplication").apply { isAccessible = true }.set(thread, app)
        }.isSuccess
        made
    }
    private var named = false

    private val audio: AudioManager by lazy {
        if (Looper.myLooper() == null) Looper.prepare()
        AudioManager::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }.newInstance(shell)
    }

    private var ear: Ear? = null
    private var recorder: Ear? = null

    private inline fun <T> plain(call: () -> T): T = try { call() } catch (wrapped: InvocationTargetException) { throw wrapped.targetException }

    override fun look(): String = buildList {
        add("android=${Build.VERSION.SDK_INT}")
        add("user=${Process.myUid()}")
        add("mode=" + runCatching { audio.mode.toString() }.getOrElse { said(it) })
        add("path=" + runCatching { plain { AudioManager::class.java.getMethod("isPstnCallAudioInterceptable").invoke(audio) }.toString() }.getOrElse { said(it) })
        add("named=$named")
        add("outputs=" + runCatching { audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }.distinct().joinToString(" ") }.getOrElse { said(it) })
        add("inputs=" + runCatching { audio.getDevices(AudioManager.GET_DEVICES_INPUTS).map { it.type }.distinct().joinToString(" ") }.getOrElse { said(it) })
    }.joinToString("\n")

    private fun said(wrong: Throwable) = (wrong.javaClass.simpleName + ": " + wrong.message.orEmpty()).replace('\n', ' ').take(300)

    @Synchronized
    override fun listen(pipe: ParcelFileDescriptor, source: Int, rate: Int) = open(pipe, source, rate, { ear }) { ear = it }

    @Synchronized
    override fun listenBoth(pipe: ParcelFileDescriptor, rate: Int) = if (audio.mode == AudioManager.MODE_IN_COMMUNICATION) both(pipe, rate) else open(pipe, MediaRecorder.AudioSource.VOICE_CALL, rate, { recorder }) { recorder = it }

    private fun open(pipe: ParcelFileDescriptor, source: Int, rate: Int, before: () -> Ear?, keep: (Ear) -> Unit): String {
        val output = ParcelFileDescriptor.AutoCloseOutputStream(pipe)
        var input: AudioRecord? = null
        return try {
            check(before()?.isAlive != true) { "Another recording is running." }
            val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
            val smallest = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            check(smallest > 0) { "This phone does not offer $rate Hz." }
            val builder = AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(maxOf(smallest * 4, rate)).setAudioSource(source)
            if (Build.VERSION.SDK_INT >= 31) builder.setContext(shell)
            // Calls of other apps have no sound source of their own. Android hands over the caller's voice instead.
            input = if (source == MediaRecorder.AudioSource.VOICE_DOWNLINK && audio.mode == AudioManager.MODE_IN_COMMUNICATION) {
                plain { AudioManager::class.java.getMethod("getCallDownlinkExtractionAudioRecord", AudioFormat::class.java).invoke(audio, format) } as AudioRecord
            } else builder.build()
            check(input.state == AudioRecord.STATE_INITIALIZED) { "This phone refuses the sound of calls." }
            input.startRecording()
            check(input.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "This phone refuses the sound of calls." }
            keep(Ear(input, output).also { it.start() })
            ""
        } catch (wrong: Exception) {
            runCatching { input?.release() }
            runCatching { output.close() }
            said(wrong)
        }
    }

    /**
     * Records a call of another app: the own microphone, and beside it what the app plays as the other side's voice.
     * The user goes on hearing the call as before.
     */
    private fun both(pipe: ParcelFileDescriptor, rate: Int): String {
        val output = ParcelFileDescriptor.AutoCloseOutputStream(pipe)
        var microphone: AudioRecord? = null
        var other: Pair<AudioRecord, () -> Unit>? = null
        return try {
            check(recorder?.isAlive != true) { "Another recording is running." }
            val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
            other = plain { voices(rate) }
            val builder = AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(rate).setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            if (Build.VERSION.SDK_INT >= 31) builder.setContext(shell)
            microphone = builder.build()
            check(microphone.state == AudioRecord.STATE_INITIALIZED && other.first.state == AudioRecord.STATE_INITIALIZED) { "This phone refuses the sound of this call." }
            other.first.startRecording()
            microphone.startRecording()
            recorder = Ear(microphone, output, other.first, other.second).also { it.start() }
            ""
        } catch (wrong: Exception) {
            runCatching { microphone?.release() }
            other?.let { runCatching { it.first.release() }; it.second() }
            runCatching { output.close() }
            said(wrong)
        }
    }

    /** What apps play as the voice of a call, copied while it goes on to the ear. The second part ends the copying. */
    private fun voices(rate: Int): Pair<AudioRecord, () -> Unit> {
        val place = "android.media.audiopolicy"
        val rules = Class.forName("$place.AudioMixingRule\$Builder")
        val rule = rules.getConstructor().newInstance().let {
            // 1 is the constant for "sounds of this use".
            rules.getMethod("addRule", AudioAttributes::class.java, Int::class.javaPrimitiveType).invoke(it, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build(), 1)
            rules.getMethod("build").invoke(it)
        }
        val mixes = Class.forName("$place.AudioMix\$Builder")
        val mix = mixes.getConstructor(Class.forName("$place.AudioMixingRule")).newInstance(rule).let {
            mixes.getMethod("setFormat", AudioFormat::class.java).invoke(it, AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            // Copy (2) and still play (1).
            mixes.getMethod("setRouteFlags", Int::class.javaPrimitiveType).invoke(it, 3)
            mixes.getMethod("build").invoke(it)
        }
        val policies = Class.forName("$place.AudioPolicy\$Builder")
        val kind = Class.forName("$place.AudioPolicy")
        val policy = policies.getConstructor(Context::class.java).newInstance(shell).let {
            policies.getMethod("addMix", mix.javaClass).invoke(it, mix)
            policies.getMethod("build").invoke(it)
        }
        val answer = AudioManager::class.java.getMethod("registerAudioPolicy", kind).invoke(audio, policy)
        check(answer == 0) { "The sound of other apps was refused ($answer)." }
        val end = { runCatching { AudioManager::class.java.getMethod("unregisterAudioPolicyAsync", kind).invoke(audio, policy) }; Unit }
        return try {
            checkNotNull(kind.getMethod("createAudioRecordSink", mix.javaClass).invoke(policy, mix) as AudioRecord?) { "The sound of other apps was refused." } to end
        } catch (wrong: Exception) {
            end()
            throw wrong
        }
    }

    @Synchronized
    override fun stopListening() {
        ear?.apply { active = false; join(2_000) }
        ear = null
    }

    @Synchronized
    override fun stopRecording() {
        recorder?.apply { active = false; join(2_000) }
        recorder = null
    }

    @Volatile private var hush = 0

    override fun stopSpeaking() { hush++ }

    override fun speak(pipe: ParcelFileDescriptor, rate: Int): String {
        var track: AudioTrack? = null
        val turn = hush
        return try {
            ParcelFileDescriptor.AutoCloseInputStream(pipe).use { input ->
                val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
                track = plain { AudioManager::class.java.getMethod("getCallUplinkInjectionAudioTrack", AudioFormat::class.java).invoke(audio, format) } as AudioTrack
                val voice = checkNotNull(track)
                voice.play()
                val part = ByteArray(rate / 5 * 2)
                var frames = 0
                while (true) {
                    var count = 0
                    while (count < part.size) { val more = input.read(part, count, part.size - count); if (more < 0) break; count += more }
                    count -= count % 2
                    if (count == 0) break
                    if (hush != turn) { voice.pause(); voice.flush(); return "" }
                    val written = voice.write(part, 0, count)
                    check(written >= 0) { "The sound was refused ($written)." }
                    frames += written / 2
                }
                // What was written still has to be heard. The position has to be read before the stop, which sets it back to 0.
                val end = System.nanoTime() + voice.bufferSizeInFrames * 1_000_000_000L / rate + 1_000_000_000L
                while (hush == turn && voice.playbackHeadPosition < frames && System.nanoTime() < end) Thread.sleep(50)
                val heard = voice.playbackHeadPosition
                if (hush != turn) { voice.pause(); voice.flush(); return "" }
                voice.stop()
                if (heard == 0) "Nothing was played ($frames written)." else ""
            }
        } catch (wrong: Throwable) {
            said(wrong)
        } finally {
            runCatching { track?.release() }
        }
    }

    /** Puts the APK the helper checked in place, with the rights of the shell. */
    override fun installUpdate(apk: ParcelFileDescriptor): String {
        val path = "/data/local/tmp/noir-helper-${System.currentTimeMillis()}.apk"
        return try {
            ParcelFileDescriptor.AutoCloseInputStream(apk).use { input ->
                File(path).outputStream().use { output ->
                    val part = ByteArray(64 * 1024)
                    var count = input.read(part)
                    while (count >= 0) {
                        output.write(part, 0, count)
                        count = input.read(part)
                    }
                }
            }
            check(File(path).length() > 0) { "the file was empty" }
            val process = ProcessBuilder("/system/bin/pm", "install", "-r", path).redirectErrorStream(true).start()
            val words = process.inputStream.bufferedReader().readText()
            val done = process.waitFor(3, TimeUnit.MINUTES)
            File(path).delete()
            when {
                !done -> "the install timed out"
                words.contains("Success") -> ""
                else -> "the installer refused: " + (words.lineSequence().firstOrNull { it.isNotBlank() } ?: "?")
            }
        } catch (wrong: Throwable) {
            runCatching { File(path).delete() }
            said(wrong)
        }
    }
    override fun destroy() {
        stopListening()
        stopRecording()
        exitProcess(0)
    }

    private class Ear(private val input: AudioRecord, private val output: ParcelFileDescriptor.AutoCloseOutputStream, private val other: AudioRecord? = null, private val end: () -> Unit = {}) : Thread("call sound") {
        @Volatile var active = true

        override fun run() {
            val part = ByteArray(3200)
            val second = ByteArray(3200)
            try {
                output.use {
                    while (active) {
                        val count = input.read(part, 0, part.size)
                        if (count < 0) break
                        // The microphone sets the pace. Of the other side, whatever has come until now is added.
                        val more = other?.read(second, 0, count, AudioRecord.READ_NON_BLOCKING) ?: 0
                        if (more > 0) mix(part, second, minOf(count, more))
                        // Fails as soon as the app has gone away. Then nobody listens any more.
                        it.write(part, 0, count)
                    }
                }
            } catch (_: java.io.IOException) {
            } finally {
                runCatching { input.stop() }
                input.release()
                other?.let { runCatching { it.stop() }; it.release() }
                end()
            }
        }
    }

    private companion object {
        const val NAME = "com.android.shell"
    }
}
