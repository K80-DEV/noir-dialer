package dev.k80.noir.dialer.backup

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class WrongPassword : IOException("password")

/**
 * A stream sealed with a password: AES-256-GCM in pieces of 1 MB, so that hours of recordings never have to fit into memory.
 * Every piece carries its place and whether it is the last one. A piece that was moved, left out or cut off is noticed.
 */
object Sealed {
    private val MARK = "NOIRPHN1".toByteArray()
    private const val PIECE = 1 shl 20
    private const val ROUNDS = 600_000

    private fun key(password: CharArray, salt: ByteArray, rounds: Int) =
        SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(password, salt, rounds, 256)).encoded, "AES")

    /** The key is made for this one file, so counting is enough for a number that is never used twice. */
    private fun cipher(mode: Int, key: SecretKeySpec, index: Long, last: Boolean) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, key, GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(if (last) 1 else 0).putLong(index).array()))
    }

    fun write(target: OutputStream, password: CharArray, rounds: Int = ROUNDS): OutputStream {
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        val out = DataOutputStream(target)
        out.write(MARK); out.writeInt(rounds); out.write(salt)
        val key = key(password, salt, rounds)
        return object : OutputStream() {
            private val open = ByteArray(PIECE)
            private var filled = 0
            private var index = 0L
            private var closed = false

            override fun write(one: Int) = write(byteArrayOf(one.toByte()), 0, 1)

            override fun write(part: ByteArray, from: Int, count: Int) {
                var at = from
                while (at < from + count) {
                    if (filled == PIECE) piece(false)
                    val more = minOf(PIECE - filled, from + count - at)
                    System.arraycopy(part, at, open, filled, more)
                    filled += more
                    at += more
                }
            }

            private fun piece(last: Boolean) {
                val sealed = cipher(Cipher.ENCRYPT_MODE, key, index++, last).doFinal(open, 0, filled)
                out.writeInt(if (last) -sealed.size else sealed.size)
                out.write(sealed)
                filled = 0
            }

            override fun close() {
                if (closed) return
                closed = true
                piece(true)
                out.close()
            }
        }
    }

    fun read(source: InputStream, password: CharArray): InputStream {
        val input = DataInputStream(source)
        if (!ByteArray(MARK.size).also(input::readFully).contentEquals(MARK)) throw IOException("not a backup of NOIR Dialer")
        val rounds = input.readInt()
        if (rounds !in 1..10_000_000) throw IOException("damaged")
        val key = key(password, ByteArray(16).also(input::readFully), rounds)
        return object : InputStream() {
            private var open = ByteArray(0)
            private var at = 0
            private var index = 0L
            private var last = false

            private fun next(): Boolean {
                while (at == open.size) {
                    if (last) return false
                    val size = input.readInt()
                    last = size < 0
                    val count = if (last) -size else size
                    if (count !in 16..PIECE + 16) throw IOException("damaged")
                    val sealed = ByteArray(count).also(input::readFully)
                    open = try { cipher(Cipher.DECRYPT_MODE, key, index++, last).doFinal(sealed) } catch (_: AEADBadTagException) { throw if (index == 1L) WrongPassword() else IOException("damaged") }
                    at = 0
                }
                return true
            }

            override fun read(): Int = if (next()) open[at++].toInt() and 0xFF else -1
            override fun read(part: ByteArray, from: Int, most: Int): Int {
                if (most == 0) return 0
                if (!next()) return -1
                val count = minOf(most, open.size - at)
                System.arraycopy(open, at, part, from, count)
                at += count
                return count
            }
            override fun close() = input.close()
        }
    }
}
