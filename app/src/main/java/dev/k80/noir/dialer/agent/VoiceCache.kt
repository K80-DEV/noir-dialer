package dev.k80.noir.dialer.agent

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * Keeps the sound of sentences that are the same in every call, above all the greeting, so that nobody waits for it to be made.
 * What the agent makes up in a call never comes here: only [fixed] sentences do.
 */
class VoiceCache(private val folder: File, private val fixed: Set<String>) {
    private val given = LinkedHashSet<String>()

    /** The sentences that came from here and could sound different by now, because another voice was chosen. */
    val used: List<String> @Synchronized get() = given.toList()

    private fun file(text: String) = File(folder, MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }.take(32))

    @Synchronized
    fun open(text: String): InputStream? {
        if (text !in fixed) return null
        return runCatching { file(text).takeIf { it.length() > HEAD }?.readBytes()?.inputStream() }.getOrNull()?.also { given += text }
    }

    fun keeps(text: String) = text in fixed

    /** [sound] has to be complete. Half a greeting would be said in every call. */
    @Synchronized
    fun keep(text: String, sound: ByteArray) {
        if (text !in fixed || sound.size <= HEAD || sound.size > MOST_BYTES) return
        runCatching {
            folder.mkdirs()
            val part = File(folder, "part")
            part.writeBytes(sound)
            if (!part.renameTo(file(text))) part.delete()
            // Sentences that were changed in the settings are not needed any more.
            folder.listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(MOST_FILES).forEach { it.delete() }
        }
    }

    /** Copies what is read, up to a limit. */
    class Copy {
        private val all = ByteArrayOutputStream()
        fun add(part: ByteArray, count: Int = part.size) { if (all.size() <= MOST_BYTES) all.write(part, 0, count) }
        fun bytes(): ByteArray = all.toByteArray()
    }

    private companion object {
        const val HEAD = 4L
        const val MOST_BYTES = 6_000_000
        const val MOST_FILES = 24
    }
}
