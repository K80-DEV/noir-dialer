package dev.k80.noir.dialer.record

import android.content.Context
import android.os.ParcelFileDescriptor
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.data.Recording
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.link.IPhoneHelper
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What a recording has to know about its call. */
data class Taped(val id: Int, val number: String, val name: String, val incoming: Boolean, val emergency: Boolean, val own: OwnTape? = null)

/** A line that records itself, into [file] in the folder of the recordings. */
class OwnTape(val file: String, val switch: (Boolean) -> Unit)

/** Lets the helper record a call into a file that belongs to this app. */
class CallRecorder(private val context: Context) {
    data class State(val call: Int = 0, val recording: Boolean = false, val problem: String = "")

    private class Run(val call: Taped, val helper: IPhoneHelper?, val file: File, val started: Long, val app: String)

    val state = MutableStateFlow(State())
    private val link = HelperLink(context)
    val folder get() = File(context.filesDir, "recordings").apply { mkdirs() }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var run: Run? = null

    /** Calls that ended while the recording was still being prepared. */
    private val ended = ConcurrentHashMap.newKeySet<Int>()

    /** [app] is the name of the other app if the call is not a normal one. */
    fun start(call: Taped, app: String = "") {
        // Emergency calls are never recorded, also not by hand.
        if (call.emergency) return
        scope.launch { lock.withLock { if (run == null && call.id !in ended) begin(call, app) } }
    }

    private suspend fun begin(call: Taped, other: String) {
        val app = PhoneApp.of(context)
        if (call.own != null) {
            if (call.own.file.isEmpty()) return fail(call, context.getString(R.string.record_no_answer))
            call.own.switch(true)
            run = Run(call, null, File(folder, File(call.own.file).name), System.currentTimeMillis(), "SIP")
            this.state.value = State(call.id, recording = true)
            return
        }
        val state = link.state()
        val helper = if (state == HelperLink.State.READY) link.connect() else null
        if (helper == null) return fail(call, context.getString(when (state) {
            HelperLink.State.MISSING -> R.string.helper_missing
            HelperLink.State.FOREIGN -> R.string.helper_foreign
            HelperLink.State.NOT_RUNNING, HelperLink.State.NOT_ALLOWED -> R.string.record_no_access
            else -> R.string.record_no_answer
        }))
        val wav = app.settings.text(FORMAT) == WAV
        val file = File(folder, DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss").format(LocalDateTime.now()) + "_${call.id}" + if (wav) ".wav" else ".m4a")
        val problem = runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_READ_WRITE).use { target ->
                link.ask(12) { helper.record(file.name, target, wav, app.settings.text(RATE).toIntOrNull() ?: 16_000, app.settings.text(GAIN).toIntOrNull() ?: 0) }
            }
        }.getOrElse { it.message ?: "?" } ?: context.getString(R.string.record_no_answer)
        if (problem.isNotEmpty()) {
            link.release()
            file.delete()
            return fail(call, problem)
        }
        run = Run(call, helper, file, System.currentTimeMillis(), other)
        this.state.value = State(call.id, recording = true)
    }

    private fun fail(call: Taped, problem: String) { state.value = State(call.id, problem = problem) }

    fun stop(call: Int, over: Boolean = false) {
        if (over) ended += call
        scope.launch {
            lock.withLock {
                val done = run?.takeIf { it.call.id == call } ?: return@withLock
                run = null
                val millis = System.currentTimeMillis() - done.started
                val problem = if (done.helper != null) link.ask(10) { done.helper.stop(done.file.name) } ?: context.getString(R.string.record_no_answer) else {
                    runCatching { done.call.own?.switch?.invoke(false) }
                    // The other process closes the file on its own time.
                    var size = -1L
                    for (wait in 1..10) { delay(400); if (done.file.length() == size) break; size = done.file.length() }
                    ""
                }
                link.release()
                // Also half a recording is worth keeping.
                if (done.file.length() > 44 && millis >= 1_000) {
                    val app = PhoneApp.of(context)
                    val made = Recording(0, done.file.name, done.call.number, done.call.name, done.call.incoming, done.started, millis, done.app)
                    val saved = made.copy(id = app.data.save(made))
                    // The words go along with the copies, so they are written first.
                    scope.launch {
                        if (app.settings.on(Settings.TRANSCRIBE)) app.transcriber.write(saved)
                        app.uploads.added(saved)
                    }
                    state.value = State(call, problem = problem)
                } else {
                    done.file.delete()
                    state.value = State(call, problem = problem.ifEmpty { context.getString(R.string.record_empty) })
                }
            }
        }
    }

    companion object {
        const val FORMAT = "record_format"
        const val WAV = "wav"
        const val RATE = "record_rate"
        const val GAIN = "record_gain"
    }
}
