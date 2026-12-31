package dev.k80.noir.dialer.agent

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.record.Transcriber
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/** The user's own sound for the moments in which the agent thinks. Only a short, quiet copy is kept. */
object OwnSound {
    /** A sound for a pause, not music. */
    const val MOST_SECONDS = 8
    private const val MOST_BYTES = MOST_SECONDS * WaitSound.RATE * 2
    private const val LOUD = 0.16

    private class Enough : Exception()
    private fun file(context: Context) = File(context.filesDir, "wait_sound")

    fun bytes(context: Context): ByteArray? = runCatching { file(context).takeIf { it.length() > 0 }?.readBytes() }.getOrNull()

    /** The sound itself, whichever is chosen. If the user's own file is gone, the chime has to do. */
    fun of(context: Context, sound: WaitSound): ByteArray = if (sound == WaitSound.OWN) bytes(context) ?: WaitSound.CHIME.sound() else sound.sound()

    /** Answers the name of the file. Throws if Android cannot read it. */
    suspend fun save(context: Context, place: Uri): String {
        val all = ByteArrayOutputStream()
        try {
            Transcriber.decode({ it.setDataSource(context, place, null) }, context.getString(R.string.cannot_play)) { part -> all.write(part); if (all.size() >= MOST_BYTES) throw Enough() }
        } catch (_: Enough) {
        }
        val sound = quiet(all.toByteArray())
        if (sound.isEmpty()) throw IOException(context.getString(R.string.cannot_play))
        val part = File(context.filesDir, "wait_sound.part")
        part.writeBytes(sound)
        if (!part.renameTo(file(context))) { part.delete(); throw IOException(context.getString(R.string.cannot_play)) }
        val name = runCatching {
            context.contentResolver.query(place, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull().orEmpty().ifBlank { context.getString(R.string.wait_own) }
        PhoneApp.of(context).settings.set(Settings.AGENT_WAIT_NAME, name)
        return name
    }

    /** Not longer than allowed, as loud as the other sounds, and without the silence many files begin with. Empty if there is nothing to hear. */
    internal fun quiet(sound: ByteArray): ByteArray {
        val values = DoubleArray(minOf(sound.size, MOST_BYTES) / 2) { ((sound[2 * it + 1].toInt() shl 8) or (sound[2 * it].toInt() and 0xFF)).toDouble() }
        val first = values.indexOfFirst { kotlin.math.abs(it) > 100 }
        if (first < 0) return ByteArray(0)
        return WaitSound.bytes(values.copyOfRange(first, values.indexOfLast { kotlin.math.abs(it) > 100 } + 1), LOUD)
    }
}
