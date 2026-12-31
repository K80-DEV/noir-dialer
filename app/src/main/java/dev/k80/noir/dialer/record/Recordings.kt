package dev.k80.noir.dialer.record

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.FileProvider
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.data.AudioVault
import dev.k80.noir.dialer.data.Recording
import dev.k80.noir.dialer.data.Talk
import dev.k80.noir.dialer.rules.Cleanup
import dev.k80.noir.dialer.rules.FileNames
import java.io.File
import java.time.ZoneId

/** What can be done with finished recordings. */
class Recordings(private val context: Context) {
    private val app = PhoneApp.of(context)
    private val folder get() = app.recorder.folder

    fun file(recording: Recording) = File(folder, File(recording.file).name)

    /** Like [file], but always readable: a sealed recording is opened into a copy first. */
    fun readable(recording: Recording) = AudioVault.openForUse(context, file(recording), app.vault)

    /** Lets [use] read it, and leaves no open copy behind. */
    inline fun <T> read(recording: Recording, use: (File) -> T): T {
        val sound = readable(recording)
        return try { use(sound) } finally { if (sound != file(recording)) sound.delete() }
    }

    fun delete(recording: Recording) {
        file(recording).delete()
        app.data.removeRecording(recording.id)
    }
    /** A message with its sound. If that is a recording as well, it stays among the recordings. */
    fun delete(talk: Talk) {
        app.data.removeTalk(talk.id)
        if (talk.file.isNotEmpty() && app.data.recordings().none { it.file == talk.file }) File(folder, File(talk.file).name).delete()
    }

    /** Older versions left the sound of deleted voicemails behind. What is new may still be on its way into the list. */
    fun sweep(now: Long = System.currentTimeMillis()) {
        val used = app.data.talks().map { it.file }.toSet()
        folder.listFiles { file -> file.name.startsWith("carrier_") && file.name !in used && file.lastModified() < now - 86_400_000L }.orEmpty().forEach { it.delete() }
    }

    /** Deletes what is older than the user wants. */
    fun tidy() {
        val days = app.settings.text(KEEP_DAYS).toIntOrNull() ?: 0
        val all = app.data.recordings()
        val old = Cleanup.old(all.map { Cleanup.Item(it.id, it.started, it.starred || it.note.isNotBlank()) }, days, System.currentTimeMillis()).toSet()
        all.filter { it.id in old }.forEach(::delete)
    }

    fun share(recording: Recording): Intent {
        val place = FileProvider.getUriForFile(context, context.packageName + ".files", readable(recording))
        return Intent.createChooser(Intent(Intent.ACTION_SEND).setType(if (recording.file.endsWith(".wav")) "audio/wav" else "audio/mp4")
            .putExtra(Intent.EXTRA_STREAM, place).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null)
    }

    /** Copies every sound file of a folder that the user has chosen. The originals stay. Answers how many were new. */
    fun import(tree: Uri, progress: (Int) -> Unit): Int {
        val known = app.data.recordings().map { it.file }.toMutableSet()
        val open = ArrayDeque(listOf(DocumentsContract.getTreeDocumentId(tree)))
        var added = 0
        while (open.isNotEmpty()) {
            val rows = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            context.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, open.removeFirst()), rows, null, null, null)?.use {
                while (it.moveToNext()) {
                    val id = it.getString(0)
                    val name = it.getString(1).orEmpty()
                    val kind = it.getString(2).orEmpty()
                    if (kind == DocumentsContract.Document.MIME_TYPE_DIR) { open += id; continue }
                    if (!kind.startsWith("audio/") && name.substringAfterLast('.').lowercase() !in KINDS) continue
                    val own = "import_" + Integer.toHexString(id.hashCode()) + "_" + name.replace(Regex("[^A-Za-z0-9+._-]"), "_").takeLast(80)
                    if (own in known) continue
                    if (runCatching { copy(DocumentsContract.buildDocumentUriUsingTree(tree, id), own, name, it.getLong(3)) }.getOrDefault(false)) {
                        known += own
                        progress(++added)
                    } else File(folder, own).delete()
                }
            }
        }
        return added
    }

    private fun copy(from: Uri, own: String, name: String, changed: Long): Boolean {
        val target = File(folder, own)
        context.contentResolver.openInputStream(from)?.use { input -> target.outputStream().use(input::copyTo) } ?: return false
        val reader = MediaMetadataRetriever()
        val millis = try {
            reader.setDataSource(target.path)
            reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        } finally {
            reader.release()
        } ?: return false
        val found = FileNames.read(name, ZoneId.systemDefault())
        val label = app.people.label(found.number) ?: found.number.ifEmpty { name.substringBeforeLast('.') }
        return app.data.save(Recording(0, own, found.number, label, found.incoming ?: true, found.at ?: changed, millis)) > 0
    }

    companion object {
        const val KEEP_DAYS = "keep_days"
        private val KINDS = setOf("m4a", "mp3", "wav", "ogg", "opus", "amr", "3gp", "aac", "flac", "mp4")
    }
}
