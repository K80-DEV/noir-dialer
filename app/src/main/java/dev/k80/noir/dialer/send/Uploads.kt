package dev.k80.noir.dialer.send

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.data.Recording
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.data.Upload
import dev.k80.noir.dialer.record.Recordings
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Sends copies of recordings to the places that the user has chosen, and keeps trying. */
class Uploads(private val context: Context, private val sender: (Kind) -> Sender = Places(context)::of) {
    private val app get() = PhoneApp.of(context)

    /** For a new recording: to every place that gets all of them. */
    fun added(recording: Recording) {
        val places = app.data.targets(app.vault).filter { it.auto }
        places.forEach { app.data.save(Upload(recording.id, it.id)) }
        if (places.isNotEmpty()) plan()
    }

    fun send(recording: Recording, target: Target) {
        app.data.save(Upload(recording.id, target.id))
        plan(true)
    }

    /** Tries everything again that did not work. */
    fun again() {
        app.data.uploads().filter { it.state == Upload.FAILED }.forEach { app.data.save(it.copy(state = Upload.WAITING, tries = 0)) }
        plan(true)
    }

    fun plan(now: Boolean = false) {
        val jobs = context.getSystemService(JobScheduler::class.java)
        if (!now && jobs.getPendingJob(JOB) != null) return
        // Somebody who presses "send" means now, also without Wi-Fi.
        val net = if (now || app.settings.on(Settings.UPLOAD_ANY_NET)) JobInfo.NETWORK_TYPE_ANY else JobInfo.NETWORK_TYPE_UNMETERED
        jobs.schedule(JobInfo.Builder(if (now) JOB_NOW else JOB, ComponentName(context, UploadJob::class.java)).setRequiredNetworkType(net).setPersisted(true).setBackoffCriteria(60_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL).build())
    }

    /** Answers whether something is left to try again. */
    fun work(stop: () -> Boolean): Boolean = synchronized(LOCK) {
        val places = app.data.targets(app.vault).associateBy { it.id }.toMutableMap()
        val rows = app.data.recordings().associateBy { it.id }
        for (upload in app.data.uploads().filter { it.state == Upload.WAITING }) {
            if (stop()) return true
            val target = places[upload.target]
            val recording = rows[upload.recording]
            if (target == null || recording == null) { app.data.removeUpload(upload); continue }
            val sounds = Recordings(context)
            val problem = if (!sounds.file(recording).isFile) Refused("${recording.file} ?")
            else runCatching { sounds.read(recording) { file -> attempt(target, parcel(recording, file)) { places[target.id] = it } } }.getOrElse { it as? Exception ?: throw it }
            app.data.save(when {
                problem == null -> upload.copy(state = Upload.SENT, problem = "")
                problem is Refused || upload.tries + 1 >= MOST -> upload.copy(state = Upload.FAILED, tries = upload.tries + 1, problem = problem.message ?: problem.javaClass.simpleName)
                else -> upload.copy(tries = upload.tries + 1, problem = problem.message ?: problem.javaClass.simpleName)
            })
        }
        app.data.uploads().any { it.state == Upload.WAITING }
    }

    /** Sends a small text, so that the user knows at once whether everything is right. Answers what is wrong, or null. */
    fun test(target: Target): String? {
        val file = File(context.cacheDir, "NOIR-Dialer-test.txt").apply { writeText("NOIR Dialer\n") }
        return synchronized(LOCK) { attempt(target, Parcel(file, file.name, "text/plain", emptyMap())) { } }?.let { it.message ?: it.javaClass.simpleName }
    }

    private fun attempt(target: Target, parcel: Parcel, renewed: (Target) -> Unit): Exception? {
        fun keep(values: Map<String, String>) {
            if (values.all { target.values[it.key] == it.value }) return
            val changed = target.copy(values = target.values + values)
            app.data.save(changed, app.vault)
            renewed(changed)
        }
        return try {
            keep(sender(target.kind).send(target, parcel))
            null
        } catch (wrong: CloudSender.Renewed) {
            keep(wrong.values)
            wrong.cause
        } catch (wrong: IOException) {
            wrong
        } catch (wrong: RuntimeException) {
            Refused(wrong.message ?: wrong.javaClass.simpleName)
        }
    }

    private fun parcel(recording: Recording, file: File) = Parcel(file, name(recording, ZoneId.systemDefault()), if (file.extension == "wav") "audio/wav" else "audio/mp4", mapOf(
        "number" to recording.number, "name" to recording.name, "direction" to if (recording.incoming) "in" else "out", "started" to Instant.ofEpochMilli(recording.started).toString(),
        "seconds" to "${recording.millis / 1000}", "app" to recording.app, "note" to recording.note, "transcript" to recording.transcript,
    ))

    companion object {
        private val LOCK = Any()
        private const val JOB = 2
        private const val JOB_NOW = 3
        private const val MOST = 12

        /** The same name every time, so that a second try never leaves two files. */
        fun name(recording: Recording, zone: ZoneId): String {
            val at = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss").format(Instant.ofEpochMilli(recording.started).atZone(zone))
            val who = listOf(recording.number, recording.name).map { it.replace(Regex("""[\\/:*?"<>|\p{Cntrl}\s]+"""), " ").trim(' ', '.').take(40) }.filter { it.isNotEmpty() }.distinct()
            return (listOf(at, if (recording.incoming) "in" else "out") + who).joinToString("_") + "." + recording.file.substringAfterLast('.')
        }
    }
}

/** Knows who sends to which kind of place. */
class Places(private val context: Context) {
    private val web by lazy { Web() }

    fun of(kind: Kind): Sender = when (kind) {
        Kind.FOLDER -> Folder(context)
        Kind.WEBDAV -> WebDav(web)
        Kind.WEBHOOK -> Webhook(web)
        Kind.SFTP -> Sftp()
        Kind.FTP -> Ftp()
        Kind.EMAIL -> Mail()
        else -> CloudSender(web)
    }
}

/** A folder on the phone, a memory card, or of any app that offers its folders to others, such as Nextcloud. */
class Folder(private val context: Context) : Sender {
    override fun send(target: Target, parcel: Parcel): Map<String, String> {
        val tree = Uri.parse(target.values[Target.TREE].orEmpty())
        val folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val made = try {
            DocumentsContract.createDocument(context.contentResolver, folder, parcel.type, parcel.name)
        } catch (wrong: SecurityException) {
            throw Refused(wrong.message ?: "folder ?")
        } ?: throw IOException("folder ?")
        try {
            (context.contentResolver.openOutputStream(made) ?: throw IOException("folder ?")).use { out -> parcel.file.inputStream().use { it.copyTo(out) } }
        } catch (wrong: Exception) {
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, made) }
            throw wrong
        }
        return emptyMap()
    }
}

class UploadJob : JobService() {
    private val stopped = java.util.concurrent.ConcurrentHashMap<Int, AtomicBoolean>()

    override fun onStartJob(params: JobParameters): Boolean {
        val stop = AtomicBoolean().also { stopped[params.jobId] = it }
        thread(name = "uploads") {
            val left = runCatching { PhoneApp.of(this).uploads.work(stop::get) }.getOrDefault(true)
            if (!stop.get()) jobFinished(params, left)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean { stopped[params.jobId]?.set(true); return true }
}
