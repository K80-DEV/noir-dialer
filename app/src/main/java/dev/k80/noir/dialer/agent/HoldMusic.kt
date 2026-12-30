package dev.k80.noir.dialer.agent

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import android.provider.OpenableColumns
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.data.Settings
import java.io.File

/**
 * Manages an optional user-uploaded hold-music audio file played while callers wait
 * behind an active agent call (or previewed in Agent settings).
 */
object HoldMusic {
    private const val DIR = "hold_music"
    private const val FILE = "track"

    @Volatile private var player: MediaPlayer? = null

    fun file(context: Context): File = File(File(context.filesDir, DIR).apply { mkdirs() }, FILE)

    fun hasTrack(context: Context): Boolean = file(context).let { it.isFile && it.length() > 0 }

    fun displayName(context: Context): String =
        PhoneApp.of(context).settings.text(Settings.HOLD_MUSIC_NAME)

    fun save(context: Context, uri: Uri): String {
        val resolver = context.contentResolver
        val label = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }.orEmpty().ifBlank { "hold-music" }
        val target = file(context)
        val temp = File(target.parentFile, "$FILE.part")
        try {
            checkNotNull(resolver.openInputStream(uri)) { "Could not read selected audio file." }.use { input ->
                temp.outputStream().buffered().use { output -> input.copyTo(output) }
            }
            if (target.exists()) target.delete()
            check(temp.renameTo(target)) { "Could not save hold music." }
            PhoneApp.of(context).settings.set(Settings.HOLD_MUSIC_NAME, label)
            return label
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    fun clear(context: Context) {
        stop()
        file(context).delete()
        PhoneApp.of(context).settings.set(Settings.HOLD_MUSIC_NAME, "")
    }

    @Synchronized
    fun start(context: Context): Boolean {
        if (!hasTrack(context)) return false
        if (player != null) return true
        return runCatching {
            val mp = MediaPlayer().apply {
                setDataSource(file(context).path)
                isLooping = true
                setVolume(0.45f, 0.45f)
                prepare()
                start()
            }
            player = mp
            true
        }.getOrDefault(false)
    }

    @Synchronized
    fun stop() {
        val current = player ?: return
        player = null
        runCatching { if (current.isPlaying) current.stop() }
        runCatching { current.release() }
    }
}
