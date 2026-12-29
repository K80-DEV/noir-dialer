package dev.k80.noir.dialer.send

import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import kotlin.concurrent.thread
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test


/** Without Android around it, whose test version breaks Java's own encryption. */
class LineSendersTest : SmallServer() {
    /** A key pair only for this test, made on the spot. */
    private val tls: SSLContext by lazy {
        val store = File.createTempFile("test", ".p12").apply { delete(); deleteOnExit() }
        val tool = ProcessBuilder(System.getProperty("java.home") + "/bin/keytool", "-genkeypair", "-keystore", store.path, "-storetype", "PKCS12", "-storepass", "testtest", "-alias", "a", "-keyalg", "RSA", "-dname", "CN=localhost", "-ext", "san=dns:localhost,ip:127.0.0.1").start()
        assertTrue(tool.waitFor(30, TimeUnit.SECONDS))
        val keys = KeyStore.getInstance("PKCS12").apply { store.inputStream().use { load(it, "testtest".toCharArray()) } }
        SSLContext.getInstance("TLS", "SunJSSE").apply { init(KeyManagerFactory.getInstance("PKIX", "SunJSSE").apply { init(keys, "testtest".toCharArray()) }.keyManagers, TrustManagerFactory.getInstance("PKIX", "SunJSSE").apply { init(keys) }.trustManagers, null) }
    }

    private fun Socket.secure(): SSLSocket = (tls.socketFactory.createSocket(this, null, port, true) as SSLSocket).apply { useClientMode = false; startHandshake() }

    /** A small FTP server that knows one user. */
    private fun ftp(said: MutableList<String>, got: ByteArrayOutputStream, encrypted: Boolean) = server { first ->
        var socket = first
        var data: ServerSocket? = null
        fun say(text: String) = socket.getOutputStream().write("$text\r\n".toByteArray())
        say("220-Hello\r\n220 ready")
        while (true) {
            val line = socket.getInputStream().line()
            if (line.isEmpty()) break
            said += line
            when (line.substringBefore(' ')) {
                "AUTH" -> { say("234 go"); socket = socket.secure() }
                "USER" -> say("331 password")
                "PASS" -> say(if (line == "PASS pass") "230 in" else "530 no")
                "CWD" -> say(if ("MKD Calls" in said) "250 ok" else "550 missing")
                "MKD" -> say("257 made")
                "EPSV" -> { data = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")); say("229 Entering (|||${data.localPort}|)") }
                "STOR" -> { say("150 go"); data!!.accept().let { if (encrypted) it.secure() else it }.use { it.getInputStream().copyTo(got) }; say("226 done") }
                "RNFR" -> say("350 and")
                else -> say("200 ok")
            }
        }
    }

    @Test fun ftpWithAndWithoutEncryption() {
        for (encrypted in listOf(false, true)) {
            val said = CopyOnWriteArrayList<String>()
            val got = ByteArrayOutputStream()
            val port = ftp(said, got, encrypted)
            val address = if (encrypted) "localhost:$port" else "ftp://127.0.0.1:$port"
            Ftp(tls.socketFactory).send(target(Kind.FTP, "ADDRESS" to address, "USER" to "me", "PASSWORD" to "pass", "FOLDER" to "Calls"), parcel)
            assertArrayEquals(sound, got.toByteArray())
            assertTrue("RNTO ${parcel.name}" in said)
            assertEquals(encrypted, said.indexOf("AUTH TLS") == 0)
            assertThrows(Refused::class.java) { Ftp(tls.socketFactory).send(target(Kind.FTP, "ADDRESS" to address, "USER" to "me", "PASSWORD" to "wrong"), parcel) }
        }
    }

    @Test fun mailCarriesTheRecording() {
        val said = CopyOnWriteArrayList<String>()
        val port = server { first ->
            var socket = first
            fun say(text: String) = socket.getOutputStream().write("$text\r\n".toByteArray())
            say("220 hi")
            var mail = false
            var input = socket.getInputStream().buffered()
            while (true) {
                val line = input.line()
                if (line.isEmpty() && !mail) break
                said += line
                if (mail) { if (line == ".") { mail = false; say("250 taken") }; continue }
                when (line.substringBefore(' ')) {
                    "STARTTLS" -> { say("220 go"); socket = socket.secure(); input = socket.getInputStream().buffered() }
                    "EHLO" -> say("250-localhost\r\n250 AUTH PLAIN")
                    "AUTH" -> say("235 in")
                    "DATA" -> { say("354 go"); mail = true }
                    else -> say("250 ok")
                }
            }
        }
        Mail(tls.socketFactory).send(target(Kind.EMAIL, "ADDRESS" to "localhost:$port", "USER" to "me@example.org", "PASSWORD" to "pass", "TO" to "a@example.org, b@example.org"), parcel)
        assertTrue(said.indexOf("STARTTLS") < said.indexOfFirst { it.startsWith("AUTH") })
        assertTrue("RCPT TO:<b@example.org>" in said)
        val start = said.indexOfFirst { it.startsWith("Content-Disposition") }
        val end = said.indexOfLast { it.startsWith("--") }
        assertArrayEquals(sound, Base64.getMimeDecoder().decode(said.subList(start + 1, end).joinToString("")))
        assertTrue(said.all { it.length < 200 })
        assertThrows(Refused::class.java) { Mail(tls.socketFactory).send(target(Kind.EMAIL, "ADDRESS" to "localhost:$port", "USER" to "me@example.org", "TO" to "a@example.org>\r\nDATA"), parcel) }
    }
}
