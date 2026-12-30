package dev.k80.noir.dialer.send

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.UserInfo
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** One connection that talks in lines, as FTP and mail do. */
internal class Line(private val host: Addresses.Host, secure: Boolean, private val tls: SSLSocketFactory) : AutoCloseable {
    var socket: Socket = Socket().apply { soTimeout = 60_000; connect(InetSocketAddress(host.name, host.port), 20_000) }
        private set
    private var input = BufferedInputStream(socket.getInputStream())

    init { if (secure) encrypt() }

    fun encrypt() {
        // Whatever was sent along before the encryption could come from anyone.
        if (input.available() > 0) throw IOException("unexpected data")
        socket = tls.over(socket, host)
        input = BufferedInputStream(socket.getInputStream())
    }

    private fun line(): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val sign = input.read()
            if (sign < 0) throw IOException("closed")
            if (sign == '\n'.code) return out.toString("UTF-8").trimEnd('\r')
            if (out.size() > 10_000) throw IOException("line too long")
            out.write(sign)
        }
    }

    /** Both FTP and mail end an answer with a line whose code is followed by a space. */
    fun answer(vararg good: Int): String {
        val all = StringBuilder()
        while (true) {
            val line = line()
            all.append(line).append('\n')
            if (all.length > 100_000) throw IOException("answer too long")
            if (line.length >= 3 && line.take(3).all(Char::isDigit) && line.getOrElse(3) { ' ' } == ' ') {
                if (line[0].digitToInt() in good) return all.toString()
                // By both rules 4 is a passing problem, 5 a lasting one.
                if (line[0] == '5') throw Refused(line.take(200)) else throw IOException(line.take(200))
            }
        }
    }

    fun ask(text: String, vararg good: Int): String {
        if ('\r' in text || '\n' in text) throw Refused("line break")
        socket.getOutputStream().run { write("$text\r\n".toByteArray()); flush() }
        return answer(*good)
    }

    override fun close() { runCatching { socket.close() } }
}

internal val usualTls get() = SSLSocketFactory.getDefault() as SSLSocketFactory

internal fun SSLSocketFactory.over(plain: Socket, host: Addresses.Host): SSLSocket {
    val made = createSocket(plain, host.name, host.port, true) as SSLSocket
    made.sslParameters = made.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
    made.startHandshake()
    return made
}

/** `ftp.example.org` with encryption; `ftp://…` without, only in one's own network. */
class Ftp(private val tls: SSLSocketFactory = usualTls) : Sender {
    override fun send(target: Target, parcel: Parcel): Map<String, String> {
        val typed = target[Field.ADDRESS].trim()
        val open = typed.startsWith("ftp://")
        val host = Addresses.host(typed, if (typed.startsWith("ftps://")) 990 else 21)
        if (open) Addresses.needOwn(host.name)
        Line(host, host.port == 990, tls).use { line ->
            line.answer(2)
            if (!open && host.port != 990) { line.ask("AUTH TLS", 2); line.encrypt() }
            if (line.ask("USER " + target[Field.USER], 2, 3).startsWith("3")) line.ask("PASS " + target[Field.PASSWORD], 2)
            if (!open) { line.ask("PBSZ 0", 2); line.ask("PROT P", 2) }
            line.ask("TYPE I", 2)
            for (part in target[Field.FOLDER].split('/').filter { it.isNotBlank() }) {
                try { line.ask("CWD $part", 2) } catch (_: Refused) { line.ask("MKD $part", 2); line.ask("CWD $part", 2) }
            }
            // The server only names a port. An address it names is ignored, so it cannot send the file elsewhere.
            val port = try {
                Regex("""\(\|\|\|(\d+)\|\)""").find(line.ask("EPSV", 2))?.groupValues?.get(1)?.toInt()
            } catch (_: Refused) {
                Regex("""\d+,\d+,\d+,\d+,(\d+),(\d+)""").find(line.ask("PASV", 2))?.let { it.groupValues[1].toInt() * 256 + it.groupValues[2].toInt() }
            } ?: throw IOException("no port")
            val data = Socket()
            data.use {
                data.soTimeout = 60_000
                data.connect(InetSocketAddress(line.socket.inetAddress, port), 20_000)
                line.ask("STOR ${parcel.name}.part", 1)
                val out = if (open) data else tls.over(data, host)
                parcel.file.inputStream().use { input -> out.getOutputStream().let { input.copyTo(it); it.flush() } }
                out.close()
            }
            line.answer(2)
            // Whoever looks into the folder never sees half a file under the right name.
            line.ask("RNFR ${parcel.name}.part", 3)
            line.ask("RNTO ${parcel.name}", 2)
            runCatching { line.ask("QUIT", 2) }
        }
        return emptyMap()
    }
}

/** Mails the recording to [Field.TO]. Always encrypted. */
class Mail(private val tls: SSLSocketFactory = usualTls, private val now: () -> ZonedDateTime = ZonedDateTime::now) : Sender {
    override fun send(target: Target, parcel: Parcel): Map<String, String> {
        val host = Addresses.host(target[Field.ADDRESS], 465)
        val from = target[Field.USER].trim()
        val to = target[Field.TO].split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
        if (to.isEmpty() || (to + from).any { !ADDRESS.matches(it) }) throw Refused("Mail address?")
        // A mail grows by a third, and hardly any server takes more than 25 MB.
        if (parcel.file.length() > 25_000_000) throw Refused("> 25 MB")
        Line(host, host.port == 465, tls).use { line ->
            line.answer(2)
            if (host.port != 465) { line.ask("EHLO localhost", 2); line.ask("STARTTLS", 2); line.encrypt() }
            line.ask("EHLO localhost", 2)
            line.ask("AUTH PLAIN " + base("\u0000$from\u0000${target[Field.PASSWORD]}"), 2)
            line.ask("MAIL FROM:<$from>", 2)
            to.forEach { line.ask("RCPT TO:<$it>", 2) }
            line.ask("DATA", 3)
            val out = line.socket.getOutputStream().buffered()
            val edge = "noir" + java.util.UUID.randomUUID().toString().replace("-", "")
            fun put(text: String) = out.write((text + "\r\n").toByteArray())
            put("From: <$from>"); put("To: " + to.joinToString { "<$it>" }); put("Subject: " + word(parcel.name))
            put("Date: " + now().format(DateTimeFormatter.ofPattern("EEE, d MMM yyyy HH:mm:ss Z", Locale.US)))
            put("Message-ID: <$edge@${from.substringAfter('@')}>"); put("MIME-Version: 1.0"); put("Content-Type: multipart/mixed; boundary=$edge"); put("")
            put("--$edge"); put("Content-Type: text/plain; charset=utf-8"); put("Content-Transfer-Encoding: base64"); put("")
            put(wrap(parcel.details.filterValues { it.isNotEmpty() }.entries.joinToString("\n") { "${it.key}: ${it.value}" }))
            put("--$edge"); put("Content-Type: ${parcel.type}"); put("Content-Transfer-Encoding: base64")
            put("Content-Disposition: attachment; filename=\"" + parcel.name.map { if (it.code in 32..126 && it != '"' && it != '\\') it else '_' }.joinToString("") + "\""); put("")
            parcel.file.inputStream().use { input ->
                // 57 bytes are one line of 76 signs.
                val part = ByteArray(57 * 512)
                while (true) {
                    var filled = 0
                    while (filled < part.size) { val got = input.read(part, filled, part.size - filled); if (got < 0) break; filled += got }
                    if (filled == 0) break
                    out.write(Base64.getMimeEncoder().encode(part.copyOf(filled)))
                    put("")
                }
            }
            put("--$edge--"); put("."); out.flush()
            line.answer(2)
            runCatching { line.ask("QUIT", 2) }
        }
        return emptyMap()
    }

    private fun base(text: String) = Base64.getEncoder().encodeToString(text.toByteArray())
    private fun wrap(text: String) = Base64.getMimeEncoder().encodeToString(text.toByteArray())
    /** A subject in pieces that no server may cut. */
    private fun word(text: String) = text.chunked(12).joinToString("\r\n ") { "=?utf-8?B?" + base(it) + "?=" }

    private companion object { val ADDRESS = Regex("""[^\s<>@,;]+@[^\s<>@,;]+""") }
}

/** The key of the server is remembered at the first time. If it is another one later, nothing is sent. */
class Sftp : Sender {
    companion object {
        @Volatile var preferPqKex: Boolean = true
    }

    override fun send(target: Target, parcel: Parcel): Map<String, String> {
        val host = Addresses.host(target[Field.ADDRESS], 22)
        val known = Known(target.values[Target.HOST_KEY].orEmpty())
        val tool = JSch().apply { hostKeyRepository = known }
        val session = tool.getSession(target[Field.USER], host.name, host.port)
        try {
            session.setPassword(target[Field.PASSWORD])
            session.setConfig("StrictHostKeyChecking", "yes")
            session.setConfig("PreferredAuthentications", "password,keyboard-interactive")
            if (preferPqKex) {
                val existingKex = session.getConfig("kex").orEmpty()
                    .split(',').filter { it.isNotBlank() }
                val pqFirst = (listOf("mlkem768x25519-sha256", "sntrup761x25519-sha512@openssh.com") + existingKex)
                    .distinct()
                    .joinToString(",")
                session.setConfig("kex", pqFirst)
            }
            session.timeout = 60_000
            session.connect(20_000)
            val channel = session.openChannel("sftp") as ChannelSftp
            channel.connect(20_000)
            if (target[Field.FOLDER].startsWith("/")) channel.cd("/")
            for (part in target[Field.FOLDER].split('/').filter { it.isNotBlank() }) try { channel.cd(quote(part)) } catch (_: SftpException) { channel.mkdir(quote(part)); channel.cd(quote(part)) }
            channel.put(parcel.file.path, quote(parcel.name + ".part"), ChannelSftp.OVERWRITE)
            // Renaming does not replace a file from an earlier try.
            runCatching { channel.rm(quote(parcel.name)) }
            channel.rename(quote(parcel.name + ".part"), quote(parcel.name))
            channel.disconnect()
        } catch (wrong: JSchException) {
            if (known.changed) throw Refused("Another key: ${known.seen}")
            if (wrong.message.orEmpty().startsWith("Auth ")) throw Refused(wrong.message!!)
            throw IOException(wrong.message, wrong)
        } catch (wrong: SftpException) {
            throw Refused(wrong.message ?: "SFTP ${wrong.id}")
        } finally {
            session.disconnect()
        }
        return mapOf(Target.HOST_KEY to known.seen)
    }

    /** The library reads * and ? as patterns. */
    private fun quote(name: String) = name.replace(Regex("""[\\*?]""")) { "\\" + it.value }

    private class Known(private val key: String) : HostKeyRepository {
        var seen = ""
        var changed = false

        override fun check(host: String?, key: ByteArray): Int {
            seen = "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(key))
            changed = this.key.isNotEmpty() && this.key != seen
            return if (changed) HostKeyRepository.CHANGED else HostKeyRepository.OK
        }

        override fun add(key: HostKey?, user: UserInfo?) = Unit
        override fun remove(host: String?, type: String?) = Unit
        override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
        override fun getKnownHostsRepositoryID() = "noir"
        override fun getHostKey(): Array<HostKey> = emptyArray()
        override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
    }
}
