package dev.k80.noir.dialer.voicemail

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicemailBoxTest {
    /** The example of RFC 2831. */
    @Test fun signsInAsTheStandardSays() {
        val asked = """realm="elwood.innosoft.com",nonce="OA6MG9tEQGm2hh",qop="auth",algorithm=md5-sess,charset=utf-8"""
        assertTrue("response=d388dad90d4bbd760a152321f2143af7," in Digest.answer(asked, "chris", "secret", "elwood.innosoft.com", "OA6MHXh6VqTrRk"))
    }

    @Test fun readsABox() {
        val said = CopyOnWriteArrayList<String>()
        val sound = ByteArray(5000) { (it * 7).toByte() }
        val mail = "From: +15550100123@example.org\r\nContent-Type: multipart/voice-message;\r\n boundary=\"x=1\"\r\n\r\n--x=1\r\nContent-Type: text/plain\r\n\r\nhi\r\n--x=1\r\nContent-Type: Audio/AMR; name=a.amr\r\nContent-Transfer-Encoding: BASE64\r\n\r\n" + Base64.getMimeEncoder().encodeToString(sound) + "\r\n--x=1--\r\n"
        val head = "From: \"Sam\" <+15550100123@example.org>\r\nDate: Fri, 02 Jan 2026 10:00:00 +0000 (UTC)\r\n\r\n"
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { door ->
            thread(isDaemon = true) {
                door.accept().use { open ->
                    val input = open.getInputStream().bufferedReader()
                    fun say(text: String) = open.getOutputStream().write("$text\r\n".toByteArray())
                    say("* OK hello")
                    while (true) {
                        val line = input.readLine() ?: break
                        val tag = line.substringBefore(' ')
                        said += line.substringAfter(' ')
                        when {
                            "CAPABILITY" in line -> say("* CAPABILITY IMAP4rev1")
                            "HEADER.FIELDS" in line -> { say("* 1 FETCH (UID 7 FLAGS (\\Seen) BODY[HEADER.FIELDS (FROM DATE)] {${head.length}}\r\n$head)"); say("* 2 FETCH (UID 9 FLAGS () BODY[HEADER.FIELDS (FROM DATE)] {2}\r\n\r\n)") }
                            "BODY.PEEK[]" in line -> say("* 1 FETCH (UID 7 BODY[] {${mail.length}}\r\n$mail)")
                        }
                        say("$tag OK done")
                    }
                }
            }
            VoicemailBox(Socket("127.0.0.1", door.localPort), "vvm.example.org").use { box ->
                box.open("me", "a\"b")
                val (first, second) = box.messages()
                assertEquals(CarrierMessage(7, "+15550100123", 1767348000000, true), first)
                assertEquals("" to false, second.number to second.read)
                val got = box.sound(7)!!
                assertEquals("audio/amr", got.kind)
                assertArrayEquals(sound, got.data)
                box.delete(setOf(7, 9))
            }
        }
        assertTrue("LOGIN \"me\" \"a\\\"b\"" in said)
        assertTrue("UID STORE 7,9 +FLAGS.SILENT (\\Deleted)" in said)
        assertFalse(said.any { "DIGEST" in it })
    }
}
