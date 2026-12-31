package dev.k80.noir.dialer.data

import android.content.Context
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.OutputStream

/**
 * Optional chunked AES-256-GCM encryption for stored call recording files using AndroidKeyStore [Vault].
 * Format: "NOIRAUD1" (8 bytes) followed by chunks of [int32 ivLen][iv][int32 cipherLen][ciphertext].
 */
object AudioVault {
    private val MAGIC = "NOIRAUD1".toByteArray(Charsets.US_ASCII)
    private const val CHUNK = 1 shl 20

    fun isEncrypted(file: File): Boolean {
        if (!file.isFile || file.length() < MAGIC.size) return false
        return runCatching {
            file.inputStream().use { input ->
                val head = ByteArray(MAGIC.size)
                input.read(head) == MAGIC.size && head.contentEquals(MAGIC)
            }
        }.getOrDefault(false)
    }

    /** Encrypts [file] in place if it is not already encrypted. Returns true if the file was modified. */
    fun encryptFile(file: File, vault: Vault): Boolean {
        if (!file.isFile || file.name.endsWith(".part") || isEncrypted(file)) return false
        val temp = File(file.parentFile, file.name + ".enc.part")
        try {
            file.inputStream().use { input ->
                DataOutputStream(temp.outputStream().buffered()).use { out ->
                    out.write(MAGIC)
                    val buf = ByteArray(CHUNK)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        val (iv, sealed) = vault.encryptBytes(buf, 0, read)
                        out.writeInt(iv.size)
                        out.write(iv)
                        out.writeInt(sealed.size)
                        out.write(sealed)
                    }
                }
            }
            // Replaces the old one in a single step. If that fails, the old one is still there.
            return temp.renameTo(file)
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    /** Decrypts [file] in place if it is encrypted. Returns true if the file was modified. */
    fun decryptFile(file: File, vault: Vault): Boolean {
        if (!isEncrypted(file)) return false
        val temp = File(file.parentFile, file.name + ".dec.part")
        try {
            temp.outputStream().buffered().use { out -> decryptToStream(file, out, vault) }
            // Replaces the old one in a single step. If that fails, the old one is still there.
            return temp.renameTo(file)
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    /** Writes plaintext bytes of [file] to [out], decrypting seamlessly if encrypted. */
    fun decryptToStream(file: File, out: OutputStream, vault: Vault) {
        if (!isEncrypted(file)) {
            file.inputStream().use { it.copyTo(out) }
            return
        }
        DataInputStream(file.inputStream().buffered()).use { input ->
            val head = ByteArray(MAGIC.size)
            input.readFully(head)
            while (input.available() > 0) {
                val ivLen = input.readInt()
                val iv = ByteArray(ivLen).also(input::readFully)
                val cipherLen = input.readInt()
                val cipher = ByteArray(cipherLen).also(input::readFully)
                out.write(vault.decryptBytes(iv, cipher))
            }
        }
    }

    /** Returns [file] directly if plain, or a decrypted temp copy in cacheDir for playback/sharing/export. */
    fun openForUse(context: Context, file: File, vault: Vault): File {
        if (!isEncrypted(file)) return file
        val dir = File(context.cacheDir, "audio_tmp").apply { mkdirs() }
        val target = File(dir, file.name)
        // Somebody may still listen to the last copy, so it is replaced and never written over.
        val part = File.createTempFile("open", ".part", dir)
        try {
            part.outputStream().buffered().use { out -> decryptToStream(file, out, vault) }
            if (!part.renameTo(target)) throw java.io.IOException(file.name)
        } finally { part.delete() }
        return target
    }

    /** What was written a moment ago may be the sound of a call that still goes on. It gets its turn at the next start. */
    fun migrateFolder(folder: File, vault: Vault): Int {
        var count = 0
        for (file in folder.listFiles().orEmpty()) {
            if (file.isFile && !file.name.endsWith(".part") && System.currentTimeMillis() - file.lastModified() > 120_000 && runCatching { encryptFile(file, vault) }.getOrDefault(false)) {
                count++
            }
        }
        return count
    }

    /** Deletes decrypted temp copies in cacheDir/audio_tmp/ older than [maxAgeMs]. */
    fun cleanCache(context: Context, maxAgeMs: Long = 3_600_000L): Int {
        val dir = File(context.cacheDir, "audio_tmp")
        if (!dir.isDirectory) return 0
        val cutoff = System.currentTimeMillis() - maxAgeMs
        var removed = 0
        for (f in dir.listFiles().orEmpty()) {
            if (f.isFile && f.lastModified() < cutoff && f.delete()) removed++
        }
        return removed
    }

    fun decryptFolder(folder: File, vault: Vault): Int {
        var count = 0
        for (file in folder.listFiles().orEmpty()) {
            if (file.isFile && !file.name.endsWith(".part") && runCatching { decryptFile(file, vault) }.getOrDefault(false)) {
                count++
            }
        }
        return count
    }
}
