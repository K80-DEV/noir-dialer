package dev.k80.noir.dialer.agent

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import android.provider.OpenableColumns
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.record.Transcriber
import java.io.File
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** The user's own hold music. [MusicHold] plays it to the other person; on this phone it is only heard as a preview in the settings. */
object HoldMusic {
    private const val DIR = "hold_music"
    private const val FILE = "track"
    private const val LOUD = 0.45f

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

    /** The music over and over, as 16-bit mono of [SpeechCutter.RATE] Hz, until cancelled or [use] throws. */
    suspend fun stream(context: Context, use: (ByteArray) -> Unit) {
        // Without a file of the user, a soft chime every few seconds tells that the line is still there.
        while (!hasTrack(context)) {
            currentCoroutineContext().ensureActive()
            use(AgentTape.convert(WaitSound.CHIME.sound(), WaitSound.RATE))
            use(ByteArray(SpeechCutter.RATE * 2 * 5))
        }
        while (true) {
            var some = false
            Transcriber.decode({ it.setDataSource(file(context).path) }, context.getString(R.string.cannot_play)) { part ->
                currentCoroutineContext().ensureActive()
                some = true
                use(softer(part))
            }
            if (!some) throw IOException(context.getString(R.string.cannot_play))
        }
    }

    /** Music that was made to be loud would crackle on the phone line. */
    internal fun softer(sound: ByteArray): ByteArray {
        val made = ByteArray(sound.size - sound.size % 2)
        for (at in made.indices step 2) {
            val value = (((sound[at + 1].toInt() shl 8) or (sound[at].toInt() and 0xFF)) * LOUD).toInt()
            made[at] = value.toByte()
            made[at + 1] = (value shr 8).toByte()
        }
        return made
    }

    @Synchronized
    fun start(context: Context): Boolean {
        if (!hasTrack(context)) return false
        if (player != null) return true
        return runCatching {
            val mp = MediaPlayer().apply {
                setDataSource(file(context).path)
                isLooping = true
                setVolume(LOUD, LOUD)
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
