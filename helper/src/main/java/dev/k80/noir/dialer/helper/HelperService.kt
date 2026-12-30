package dev.k80.noir.dialer.helper

import android.app.Service
import android.content.Intent
import android.media.MediaRecorder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import dev.k80.noir.dialer.link.IPhoneHelper
import dev.k80.noir.dialer.link.M4aFile
import dev.k80.noir.dialer.link.WavFile
import dev.k80.noir.dialer.link.louder
import java.io.InputStream
import kotlin.concurrent.thread

/** What NOIR Dialer may ask for. The permission in the manifest keeps every other app out. */
class HelperService : Service() {
    /** One recording. [end] makes its sound stop, whichever way it comes. */
    private class Run(val id: String, val end: () -> Unit) { @Volatile var problem = ""; lateinit var worker: Thread }

    private val access by lazy { SoundAccess(this, "sound", persistent = true) }
    private var run: Run? = null

    override fun onCreate() {
        super.onCreate()
        access.startWatching()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_WARM) {
            access.startWatching()
            access.warmAsync()
        }
        return START_STICKY
    }

    companion object {
        const val ACTION_WARM = "dev.k80.noir.dialer.helper.WARM"
    }

    override fun onBind(intent: Intent): IBinder = object : IPhoneHelper.Stub() {
        override fun version() = 5
        override fun agentAccess(): Int {
            val status = access.awaitManager()
            return if (status != 0) status else if (access.connect() == null) 3 else 0
        }
        // Keep state() fast for UI status polling; agentAccess() and begin() handle cold-start waiting.
        override fun state() = access.state().let { if (it != 0 && BackupEar.ready(this@HelperService)) 0 else it }
        override fun record(id: String, file: ParcelFileDescriptor, wav: Boolean, rate: Int, gain: Int) = begin(id, file, wav, rate, gain)
        override fun stop(id: String) = finish(id)
        override fun canTalk() = runCatching { access.connect()?.look().orEmpty().lineSequence().any { it == "path=true" } }.getOrDefault(false)
        override fun listen(pipe: ParcelFileDescriptor, rate: Int) = pipe.use {
            // Only the other side. The agent must not answer its own voice.
            runCatching { access.connect()?.listen(it, MediaRecorder.AudioSource.VOICE_DOWNLINK, rate) }.fold({ it ?: getString(R.string.no_access) }, { it.message ?: "?" })
        }
        override fun stopSpeaking() { runCatching { access.connected()?.stopSpeaking() } }
        override fun stopListening() { runCatching { access.connected()?.stopListening() } }
        override fun speak(pipe: ParcelFileDescriptor, rate: Int) = pipe.use {
            runCatching { access.connect()?.speak(it, rate) }.fold({ it ?: getString(R.string.no_access) }, { it.message ?: "?" })
        }
        override fun installUpdate(apk: ParcelFileDescriptor, sha256: String, versionCode: Long): String =
            runCatching { UpdateInstaller.install(this@HelperService, access, apk, sha256, versionCode) }
                .getOrElse { it.message ?: "?" }
    }

    @Synchronized
    private fun begin(id: String, file: ParcelFileDescriptor, wav: Boolean, rate: Int, gain: Int): String {
        fun no(why: String) = why.also { file.close() }
        if (run?.worker?.isAlive == true) return no(getString(R.string.busy))
        if (rate !in 8_000..48_000) return no(getString(R.string.no_access))
        val (sound, made) = try {
            if (access.awaitManager() == 0) shell(id, rate) else backup(id, rate)
        } catch (wrong: Exception) {
            return no(wrong.message ?: "?")
        }
        made.worker = thread(name = "recording") {
            // A full disk must end the recording, never more than that.
            runCatching { file.use { copy(sound, it, wav, rate, gain) } }.onFailure { made.problem = it.message ?: "?" }
        }
        run = made
        return ""
    }

    private fun shell(id: String, rate: Int): Pair<InputStream, Run> {
        val sound = checkNotNull(access.connect()) { getString(R.string.no_access) }
        val (from, to) = ParcelFileDescriptor.createPipe()
        val problem = runCatching { sound.listenBoth(to, rate) }.getOrElse { it.message ?: "?" }
        runCatching { to.close() }
        if (problem.isNotEmpty()) { from.close(); access.release(); error(problem) }
        return ParcelFileDescriptor.AutoCloseInputStream(from) to Run(id) { runCatching { sound.stopRecording() } }
    }

    private fun backup(id: String, rate: Int): Pair<InputStream, Run> {
        check(BackupEar.ready(this)) { getString(R.string.no_access) }
        val input = BackupEar.open(rate)
        val stream = object : InputStream() {
            @Volatile var over = false
            override fun read() = error("Only whole parts are read.")
            override fun read(part: ByteArray, from: Int, most: Int): Int {
                if (over) return -1
                val count = input.read(part, from, most)
                return if (count <= 0) -1 else count
            }
            override fun close() { runCatching { input.stop() }; input.release() }
        }
        return stream to Run(id) { stream.over = true }
    }

    private fun copy(sound: InputStream, to: ParcelFileDescriptor, wav: Boolean, rate: Int, gain: Int) = sound.use { input ->
        (if (wav) WavFile(to.fileDescriptor, rate) else M4aFile(to.fileDescriptor, rate, rate * 4)).use { output ->
            val part = ByteArray(6400)
            while (true) {
                // A sample has two bytes. Never start a part in the middle of one.
                var count = 0
                while (count < part.size) { val more = input.read(part, count, part.size - count); if (more < 0) break; count += more }
                count -= count % 2
                if (count == 0) break
                louder(part, count, gain)
                output.write(part, count)
            }
        }
    }

    @Synchronized
    private fun finish(id: String): String {
        val done = run?.takeIf { it.id == id } ?: return ""
        done.end()
        done.worker.join(6_000)
        run = null
        return done.problem
    }

    override fun onDestroy() {
        access.stopWatching()
        thread { run?.let { finish(it.id) }; access.release() }
        super.onDestroy()
    }
}
