package dev.k80.noir.dialer.data

import android.content.Context
import android.net.Uri
import dev.k80.noir.dialer.rules.Numbers
import java.io.File

/** Pictures and videos that fill the screen while it rings, for everybody or for one number. They are copied into the app. */
class Pictures(private val context: Context) {
    private val folder = File(context.filesDir, "ringing").apply { mkdirs() }

    /** Numbers are written in many ways, so only their last digits are the name of the file. */
    private fun name(number: String?) = if (number == null) "all" else "n" + Numbers.clean(number).filter(Char::isDigit).takeLast(9)

    private fun own(number: String?): File? = name(number).let { name -> folder.listFiles { file -> file.nameWithoutExtension == name }?.firstOrNull() }

    fun has(number: String?) = own(number) != null

    /** The one for this number, or the one for everybody. */
    fun find(number: String): File? = number.takeIf { it.isNotEmpty() }?.let(::own) ?: own(null)

    fun set(number: String?, from: Uri): Boolean {
        val video = context.contentResolver.getType(from).orEmpty().startsWith("video/")
        val part = File(folder, "part.tmp")
        val good = runCatching { context.contentResolver.openInputStream(from)?.use { input -> part.outputStream().use { input.copyTo(it) } } != null && part.length() in 1..MOST }.getOrDefault(false)
        if (!good) { part.delete(); return false }
        remove(number)
        return part.renameTo(File(folder, name(number) + if (video) ".video" else ".picture"))
    }

    fun remove(number: String?) { own(number)?.delete() }

    private companion object { const val MOST = 200_000_000L }
}
