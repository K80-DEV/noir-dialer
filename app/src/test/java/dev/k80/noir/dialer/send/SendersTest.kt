package dev.k80.noir.dialer.send

import java.net.InetAddress
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Every sender talks to a small server of its own here. No real service is asked. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SendersTest : SmallServer() {
    private class Asked(val method: String, val path: String, val headers: Map<String, String>, val body: ByteArray)
    private val asked = CopyOnWriteArrayList<Asked>()


    private fun web(answer: (Asked) -> Triple<Int, Map<String, String>, String>): Int = server { socket ->
        val input = socket.getInputStream().buffered()
        while (true) {
            val first = input.line().split(' ')
            if (first.size < 2) break
            val headers = generateSequence { input.line().takeIf { it.isNotEmpty() } }.associate { it.substringBefore(':').lowercase() to it.substringAfter(": ") }
            val got = Asked(first[0], first[1], headers, input.readNBytes(headers["content-length"]?.toInt() ?: 0)).also { asked += it }
            val (code, more, text) = answer(got)
            socket.getOutputStream().write(("HTTP/1.1 $code X\r\nContent-Length: ${text.toByteArray().size}\r\n" + more.map { "${it.key}: ${it.value}\r\n" }.joinToString("") + "\r\n$text").toByteArray())
        }
    }

    private fun ByteArray.has(other: ByteArray) = String(this, Charsets.ISO_8859_1).contains(String(other, Charsets.ISO_8859_1))

    @Test fun webDavMakesTheMissingFolder() {
        var made = false
        val port = web { if (it.method == "MKCOL") { made = true; Triple(201, emptyMap(), "") } else Triple(if (made) 201 else 409, emptyMap(), "") }
        WebDav(Web()).send(target(Kind.WEBDAV, "ADDRESS" to "http://127.0.0.1:$port/dav/Calls/", "USER" to "me", "PASSWORD" to "pass"), parcel)
        assertEquals(listOf("PUT", "MKCOL", "PUT"), asked.map { it.method })
        assertEquals("/dav/Calls/2026-01-02_in_Zo%C3%AB.m4a", asked.last().path)
        assertEquals("Basic " + Base64.getEncoder().encodeToString("me:pass".toByteArray()), asked.last().headers["authorization"])
        assertArrayEquals(sound, asked.last().body)
    }

    @Test fun passwordsAreNotTakenElsewhere() {
        val port = web { Triple(302, mapOf("Location" to "http://127.0.0.1:1/"), "") }
        assertThrows(Refused::class.java) { Webhook(Web()).send(target(Kind.WEBHOOK, "ADDRESS" to "http://127.0.0.1:$port/", "TOKEN" to "secret"), parcel) }
        assertEquals(1, asked.size)
        assertEquals("Bearer secret", asked[0].headers["authorization"])
        assertTrue(asked[0].body.has(sound) && asked[0].body.has("+15550100123".toByteArray()))
        assertThrows(Refused::class.java) { Web().address("http://8.8.8.8/") }
        assertFalse(Addresses.own(InetAddress.getByName("172.32.0.1")))
        for (own in listOf("10.1.2.3", "192.168.1.1", "100.64.0.1", "fd00::1", "127.0.0.1")) assertTrue(own, Addresses.own(InetAddress.getByName(own)))
    }

    @Test fun cloudsGetTheFile() {
        var port = 0
        port = web {
            when {
                it.path.contains("/token") -> Triple(200, emptyMap(), """{"access_token":"new","refresh_token":"next","expires_in":3600}""")
                it.path.contains("createUploadSession") -> Triple(200, emptyMap(), """{"uploadUrl":"http://127.0.0.1:$port/session"}""")
                it.path.contains("uploadType") -> Triple(200, mapOf("Location" to "http://127.0.0.1:$port/session"), "{}")
                it.path.contains("drive/v3/files?q") -> Triple(200, emptyMap(), """{"files":[]}""")
                it.path.contains("2.0/folders") -> Triple(409, emptyMap(), """{"context_info":{"conflicts":[{"id":"77"}]}}""")
                else -> Triple(200, emptyMap(), """{"id":"5"}""")
            }
        }
        val sender = CloudSender(Web(), { 1000L }) { it.replace(Regex("^https://[^/]+"), "http://127.0.0.1:$port") }
        for (kind in listOf(Kind.DROPBOX, Kind.DRIVE, Kind.ONEDRIVE, Kind.BOX)) {
            asked.clear()
            val got = sender.send(target(kind, "APP_ID" to "id", "FOLDER" to "Calls", "refresh" to "old"), parcel)
            assertEquals(mapOf("access" to "new", "refresh" to "next", "until" to "3601000"), got)
            assertTrue(String(asked[0].body).contains("refresh_token=old"))
            assertTrue("$kind", asked.last().body.has(sound))
            assertTrue(asked.drop(1).filter { it.path != "/session" }.all { it.headers["authorization"] == "Bearer new" })
            if (kind == Kind.ONEDRIVE) assertEquals(null, asked.last().headers["authorization"])
            if (kind == Kind.DROPBOX) assertEquals("/" + parcel.name, JSONObject(asked.last().headers["dropbox-api-arg"]!!).getString("path"))
            if (kind == Kind.BOX) assertTrue(asked.last().body.has("\"77\"".toByteArray()))
        }
        asked.clear()
        assertTrue(sender.send(target(Kind.DROPBOX, "access" to "still", "until" to "9999999"), parcel).isEmpty())
        assertEquals(1, asked.size)
    }

    @Test fun aRenewedSignInIsKeptEvenIfSendingFails() {
        val port = web { if (it.path.contains("/token")) Triple(200, emptyMap(), """{"access_token":"a","refresh_token":"r"}""") else Triple(503, emptyMap(), "") }
        val sender = CloudSender(Web()) { it.replace(Regex("^https://[^/]+"), "http://127.0.0.1:$port") }
        assertEquals("r", assertThrows(CloudSender.Renewed::class.java) { sender.send(target(Kind.BOX, "refresh" to "old"), parcel) }.values["refresh"])
    }

    @Test fun theBrowserComesBack() {
        val port = web { Triple(200, emptyMap(), """{"access_token":"a","refresh_token":"r","expires_in":1}""") }
        val sender = CloudSender(Web()) { it.replace(Regex("^https://[^/]+"), "http://127.0.0.1:$port") }
        CloudLogin(target(Kind.ONEDRIVE, "APP_ID" to "id")).use { login ->
            val state = Regex("state=([^&]+)").find(login.address)!!.groupValues[1]
            thread { for (path in listOf("favicon.ico", "?code=evil&state=wrong", "?code=word&state=$state")) runCatching { java.net.URL(CloudLogin.BACK.replace("localhost", "127.0.0.1") + path).readText() } }
            assertEquals("r", login.finish(sender, "ok")["refresh"])
            assertTrue(String(asked.single().body).contains("code=word&"))
            assertFalse(login.address.contains(Regex("code_verifier=([^&]+)").find(String(asked[0].body))!!.groupValues[1]))
        }
    }
}
