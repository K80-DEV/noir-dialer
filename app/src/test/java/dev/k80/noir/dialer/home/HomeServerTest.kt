package dev.k80.noir.dialer.home

import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class HomeServerTest {
    private var time = 1_000_000L
    private val acted = mutableListOf<String>()
    private val sound = File.createTempFile("sound", ".m4a").apply { writeText("0123456789") }
    private val door = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
    private val server = HomeServer(door, "abcde23456", object : HomePages {
        override fun read(path: String, query: Map<String, String>): Any? = if (path == "log") JSONArray().put(JSONObject().put("name", "<b>Sam</b>")) else null
        override fun act(path: String, asked: JSONObject) = acted.add(path)
        override fun sound(id: Long) = if (id == 1L) sound to "Zoë.m4a" else null
        override fun asset(name: String) = name.toByteArray()
    }, { time })

    @After fun close() { server.close(); sound.delete() }

    private fun ask(method: String, path: String, body: String = "", cookie: String = "", host: String = "192.168.1.5:8471", origin: String = "https://192.168.1.5:8471", more: String = ""): Pair<Int, String> = Socket("127.0.0.1", door.localPort).use {
        it.getOutputStream().write("$method $path HTTP/1.1\r\nHost: $host\r\nOrigin: $origin\r\nContent-Type: application/json\r\nCookie: $cookie\r\n${more}Content-Length: ${body.length}\r\n\r\n$body".toByteArray())
        it.shutdownOutput()
        val text = it.getInputStream().readBytes().decodeToString()
        text.split(' ')[1].toInt() to text
    }

    private fun enter() = Regex("noirdialer=([^;]+)").find(ask("POST", "/api/enter", """{"code":"ABCDE 23456"}""").second)!!.value

    @Test fun nothingWithoutTheCode() {
        assertEquals(200, ask("GET", "/").first)
        for (path in listOf("/api/log", "/sound/1", "/api/live", "/api/about")) assertEquals(401, ask("GET", path).first)
        assertEquals(401, ask("POST", "/api/call", "{}").first)
        assertTrue(acted.isEmpty())
        val visitor = enter()
        assertTrue(ask("GET", "/api/log", cookie = visitor).second.contains("Sam"))
        time += 3_700_000
        assertEquals(401, ask("GET", "/api/log", cookie = visitor).first)
    }

    @Test fun guessingIsSlow() {
        repeat(5) { assertEquals(401, ask("POST", "/api/enter", """{"code":"x"}""").first) }
        assertEquals(429, ask("POST", "/api/enter", """{"code":"abcde23456"}""").first)
        time += 61_000
        enter()
    }

    @Test fun otherWebsitesCannotUseIt() {
        val visitor = enter()
        assertEquals(421, ask("GET", "/api/log", cookie = visitor, host = "evil.example").first)
        assertEquals(403, ask("POST", "/api/call", "{}", visitor, origin = "https://evil.example").first)
        assertTrue(acted.isEmpty())
        assertEquals(200, ask("POST", "/api/call", "{}", visitor).first)
        assertEquals(listOf("call"), acted)
        assertEquals(200, ask("POST", "/api/leave", "{}", visitor).first)
        assertEquals(401, ask("GET", "/api/log", cookie = visitor).first)
    }

    @Test fun partsOfARecording() {
        val visitor = enter()
        val (code, text) = ask("GET", "/sound/1?save=1", cookie = visitor, more = "Range: bytes=2-4\r\n")
        assertEquals(206, code)
        assertTrue(text.endsWith("\r\n\r\n234") && "bytes 2-4/10" in text && "Zo%C3%AB.m4a" in text)
        assertTrue(ask("GET", "/sound/1", cookie = visitor, more = "Range: bytes=-3\r\n").second.endsWith("\r\n\r\n789"))
        assertEquals(416, ask("GET", "/sound/1", cookie = visitor, more = "Range: bytes=10-\r\n").first)
        assertEquals(404, ask("GET", "/sound/2", cookie = visitor).first)
        assertFalse(ask("GET", "/page.js", cookie = visitor).second.contains("Set-Cookie"))
    }
}
