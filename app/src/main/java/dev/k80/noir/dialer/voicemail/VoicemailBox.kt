package dev.k80.noir.dialer.voicemail

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Socket
import java.security.MessageDigest
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale

/** One message in the box of the carrier. */
data class CarrierMessage(val uid: Long, val number: String, val at: Long, val read: Boolean)

class CarrierSound(val kind: String, val data: ByteArray)

/** Reads the voicemail box of a carrier, which is a small mail server by the OMTP standard. */
class VoicemailBox(private val socket: Socket, private val host: String) : AutoCloseable {
    private val input = BufferedInputStream(socket.getInputStream())
    private var count = 0

    /** One answer: a line, and the piece of data that may be in it. */
    private class Part(val text: String, val data: ByteArray?)

    private fun line(): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val sign = input.read()
            if (sign < 0) throw IOException("closed")
            if (sign == 10) return out.toString("ISO-8859-1").trimEnd('\r')
            if (out.size() > 100_000) throw IOException("line too long")
            out.write(sign)
        }
    }

    private fun part(): Part {
        var text = line()
        var data: ByteArray? = null
        while (true) {
            val size = Regex("""\{(\d+)\}$""").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: return Part(text, data)
            if (size > MOST) throw IOException("too large")
            data = ByteArray(size)
            var at = 0
            while (at < size) { val got = input.read(data, at, size - at); if (got < 0) throw IOException("closed"); at += got }
            text += " " + line()
        }
    }

    private fun send(text: String) = socket.getOutputStream().run { write((text + "\r\n").toByteArray()); flush() }

    private fun ask(text: String): List<Part> {
        val tag = "n${++count}"
        send("$tag $text")
        return answer(tag)
    }

    private fun answer(tag: String): List<Part> = buildList {
        while (true) {
            val part = part()
            if (part.text.startsWith("$tag ")) { if (part.text.startsWith("$tag OK")) return@buildList; throw IOException(part.text.removePrefix("$tag ").take(200)) }
            add(part)
            if (size > 5_000) throw IOException("answer too long")
        }
    }

    fun open(user: String, password: String) {
        if (!line().startsWith("* OK")) throw IOException("no voicemail server")
        val can = ask("CAPABILITY").joinToString(" ") { it.text }.uppercase()
        if ("AUTH=DIGEST-MD5" in can) digest(user, password) else ask("LOGIN ${quote(user)} ${quote(password)}")
        ask("SELECT INBOX")
    }

    private fun quote(text: String): String {
        if (text.any { it < ' ' }) throw IOException("sign in")
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }

    /** The password itself is not sent, because many carriers use no encryption inside of their network. */
    private fun digest(user: String, password: String) {
        val tag = "n${++count}"
        send("$tag AUTHENTICATE DIGEST-MD5")
        val asked = part().text.takeIf { it.startsWith("+ ") }?.let { String(Base64.getDecoder().decode(it.drop(2).trim())) } ?: throw IOException("sign in")
        val own = Base64.getEncoder().encodeToString(ByteArray(16).also(java.security.SecureRandom()::nextBytes))
        send(Base64.getEncoder().encodeToString(Digest.answer(asked, user, password, host, own).toByteArray()))
        val next = part().text
        if (next.startsWith("+")) { send(""); answer(tag) } else if (!next.startsWith("$tag OK")) throw IOException(next.removePrefix("$tag ").take(200))
    }

    fun messages(): List<CarrierMessage> = ask("UID FETCH 1:* (UID FLAGS BODY.PEEK[HEADER.FIELDS (FROM DATE)])").mapNotNull { part ->
        val uid = Regex("""\bUID (\d+)""").find(part.text)?.groupValues?.get(1)?.toLong() ?: return@mapNotNull null
        val head = String(part.data ?: return@mapNotNull null, Charsets.ISO_8859_1)
        fun field(name: String) = Regex("(?im)^$name:\\s*(.*(?:\\r?\\n[ \\t].*)*)").find(head)?.groupValues?.get(1)?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        CarrierMessage(uid, Regex("""\+?\d{3,}""").find(field("From"))?.value.orEmpty(), time(field("Date")) ?: System.currentTimeMillis(), "\\Seen" in part.text)
    }

    private fun time(text: String) = runCatching { ZonedDateTime.parse(text.replace(Regex(" \\(.*\\)$"), ""), DateTimeFormatter.ofPattern("[EEE, ]d MMM yyyy HH:mm:ss [Z][zzz]", Locale.US)).toInstant().toEpochMilli() }.getOrNull()

    fun sound(uid: Long): CarrierSound? = ask("UID FETCH $uid BODY.PEEK[]").firstNotNullOfOrNull { it.data }?.let(Mime::sound)

    fun seen(uid: Long) { ask("UID STORE $uid +FLAGS.SILENT (\\Seen)") }
    fun delete(uids: Collection<Long>) { if (uids.isNotEmpty()) { ask("UID STORE ${uids.joinToString(",")} +FLAGS.SILENT (\\Deleted)"); ask("EXPUNGE") } }

    override fun close() { runCatching { send("bye LOGOUT") }; runCatching { socket.close() } }

    private companion object { const val MOST = 20_000_000 }
}

/** The way to sign in from RFC 2831. */
object Digest {
    private fun md5(bytes: ByteArray) = MessageDigest.getInstance("MD5").digest(bytes)
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    fun answer(asked: String, user: String, password: String, host: String, own: String): String {
        val fields = Regex("""([a-z-]+)=(?:"([^"]*)"|([^,]*))""").findAll(asked).associate { it.groupValues[1] to it.groupValues[2].ifEmpty { it.groupValues[3] } }
        val nonce = fields["nonce"] ?: throw IOException("sign in")
        val realm = fields["realm"].orEmpty()
        val place = "imap/$host"
        val first = md5("$user:$realm:$password".toByteArray()) + ":$nonce:$own".toByteArray()
        val made = hex(md5((hex(md5(first)) + ":$nonce:00000001:$own:auth:" + hex(md5("AUTHENTICATE:$place".toByteArray()))).toByteArray()))
        fun safe(text: String) = text.replace("\\", "\\\\").replace("\"", "\\\"")
        return "username=\"${safe(user)}\",realm=\"${safe(realm)}\",nonce=\"$nonce\",cnonce=\"$own\",nc=00000001,qop=auth,digest-uri=\"$place\",response=$made,charset=utf-8"
    }
}

/** Finds the sound in a mail. */
object Mime {
    fun sound(mail: ByteArray): CarrierSound? = sound(String(mail, Charsets.ISO_8859_1), 0)

    private fun sound(text: String, deep: Int): CarrierSound? {
        val cut = Regex("\r?\n\r?\n").find(text) ?: return null
        val head = text.substring(0, cut.range.first).replace(Regex("\r?\n[ \t]+"), " ")
        val body = text.substring(cut.range.last + 1)
        fun field(name: String) = Regex("(?im)^$name:\\s*(.*)").find(head)?.groupValues?.get(1)?.trim().orEmpty()
        val kind = field("Content-Type")
        if (kind.startsWith("multipart/", true) && deep < 5) {
            val edge = Regex("""boundary="?([^";]+)"?""", RegexOption.IGNORE_CASE).find(kind)?.groupValues?.get(1) ?: return null
            return body.split("--$edge").drop(1).firstNotNullOfOrNull { sound(it.removePrefix("\r\n").removePrefix("\n"), deep + 1) }
        }
        if (!kind.startsWith("audio/", true)) return null
        val data = if (field("Content-Transfer-Encoding").equals("base64", true)) runCatching { Base64.getMimeDecoder().decode(body.trim()) }.getOrNull() ?: return null else body.toByteArray(Charsets.ISO_8859_1)
        return CarrierSound(kind.substringBefore(';').trim().lowercase(), data)
    }
}
