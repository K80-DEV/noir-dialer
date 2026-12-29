package dev.k80.noir.dialer.home

import dev.k80.noir.dialer.send.Addresses
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/** What the page asks for, after the visitor has shown the code. */
interface HomePages {
    fun read(path: String, query: Map<String, String>): Any?
    fun act(path: String, asked: JSONObject): Boolean
    fun sound(id: Long): Pair<File, String>?
    fun asset(name: String): ByteArray?
}

/**
 * A small web server for the own network. Whoever comes from elsewhere is not even answered. Without the code there is only the page to enter it.
 */
class HomeServer(private val door: ServerSocket, private val code: String, private val pages: HomePages, private val now: () -> Long = System::currentTimeMillis, private val here: (InetAddress) -> Boolean = { true }) : AutoCloseable {
    private val visitors = ConcurrentHashMap<String, Long>()
    private var wrong = 0
    private var shutUntil = 0L
    /** When somebody last used the page. */
    @Volatile var used = now()
        private set

    private val work = ThreadPoolExecutor(1, 12, 30, TimeUnit.SECONDS, SynchronousQueue(), Executors.defaultThreadFactory())

    init {
        Thread({
            while (!door.isClosed) {
                val visitor = try { door.accept() } catch (_: IOException) { if (door.isClosed) break else continue }
                try { work.execute { visitor.use { runCatching { serve(it) } } } } catch (_: RejectedExecutionException) { runCatching { visitor.close() } }
            }
        }, "home page").apply { isDaemon = true }.start()
    }

    override fun close() { runCatching { door.close() }; work.shutdownNow(); visitors.clear() }

    private class Asked(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>, val body: String)
    private class Answer(val code: Int, val type: String, val body: ByteArray = ByteArray(0), val more: Map<String, String> = emptyMap(), val file: File? = null, val from: Long = 0, val count: Long = body.size.toLong())

    private fun serve(visitor: Socket) {
        if (!Addresses.own(visitor.inetAddress) || !here(visitor.localAddress)) return
        visitor.soTimeout = 15_000
        val input = BufferedInputStream(visitor.getInputStream())
        while (true) {
            val asked = read(input) ?: return
            val answer = try { answer(asked) } catch (_: Exception) { Answer(500, TEXT) }
            val out = visitor.getOutputStream().buffered()
            val head = StringBuilder("HTTP/1.1 ${answer.code} -\r\nContent-Type: ${answer.type}\r\nContent-Length: ${answer.count}\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\nReferrer-Policy: no-referrer\r\n" +
                "Content-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; media-src 'self'; connect-src 'self'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'\r\n")
            for ((name, value) in answer.more) head.append(name).append(": ").append(value).append("\r\n")
            out.write(head.append("\r\n").toString().toByteArray())
            if (answer.file == null) out.write(answer.body) else RandomAccessFile(answer.file, "r").use { file ->
                file.seek(answer.from)
                val part = ByteArray(65_536)
                var left = answer.count
                while (left > 0) { val got = file.read(part, 0, minOf(left, part.size.toLong()).toInt()); if (got < 0) return; out.write(part, 0, got); left -= got }
            }
            out.flush()
        }
    }

    private fun line(input: InputStream): String? {
        val out = StringBuilder()
        while (true) {
            val sign = input.read()
            if (sign < 0) return null
            if (sign == 10) return out.toString().trimEnd('\r')
            if (out.length > 8_000) throw IOException("too long")
            out.append(sign.toChar())
        }
    }

    private fun read(input: InputStream): Asked? {
        val first = line(input)?.split(' ')?.takeIf { it.size == 3 } ?: return null
        val headers = HashMap<String, String>()
        while (true) {
            val line = line(input) ?: return null
            if (line.isEmpty()) break
            if (headers.size > 100) return null
            headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':').trim()
        }
        if ("transfer-encoding" in headers) return null
        val size = headers["content-length"]?.let { it.toIntOrNull() ?: return null } ?: 0
        if (size !in 0..100_000) return null
        val body = ByteArray(size)
        var at = 0
        while (at < size) { val got = input.read(body, at, size - at); if (got < 0) return null; at += got }
        fun plain(text: String) = java.net.URLDecoder.decode(text, "UTF-8")
        val query = first[1].substringAfter('?', "").split('&').filter { '=' in it }.associate { plain(it.substringBefore('=')) to plain(it.substringAfter('=')) }
        return Asked(first[0], first[1].substringBefore('?'), query, headers, String(body))
    }

    private fun answer(asked: Asked): Answer {
        // Another website could point its own name at this phone. The page is only there under the plain address.
        val host = asked.headers["host"].orEmpty()
        if (!HOST.matches(host)) return Answer(421, TEXT)
        if (asked.method == "GET") STATIC[asked.path]?.let { (name, type) -> return pages.asset(name)?.let { Answer(200, type, it) } ?: Answer(404, TEXT) }
        if (asked.method == "POST") {
            // Only the page itself may ask for something to be done.
            if (asked.headers["origin"] != "https://$host" && asked.headers["origin"] != "http://$host") return Answer(403, TEXT)
            if (!asked.headers["content-type"].orEmpty().startsWith("application/json")) return Answer(415, TEXT)
        } else if (asked.method != "GET") return Answer(405, TEXT)
        if (asked.path == "/api/enter" && asked.method == "POST") return enter(JSONObject(asked.body).optString("code"))
        val visitor = asked.headers["cookie"].orEmpty().split(';').firstOrNull { it.trim().startsWith("$COOKIE=") }?.substringAfter('=')?.trim().orEmpty()
        val last = visitors[visitor]
        if (last == null || now() - last > STAY) { visitors.remove(visitor); return Answer(401, TEXT) }
        visitors[visitor] = now()
        // The page asks for calls every other second. That is not somebody using it.
        if (asked.path != "/api/live") used = now()
        if (asked.path == "/api/leave") { visitors.remove(visitor); return Answer(200, JSON, "{}".toByteArray()) }
        if (asked.method == "POST") return if (pages.act(asked.path.removePrefix("/api/"), JSONObject(asked.body))) Answer(200, JSON, "{}".toByteArray()) else Answer(403, TEXT)
        if (asked.path.startsWith("/sound/")) return sound(asked)
        return pages.read(asked.path.removePrefix("/api/"), asked.query)?.let { Answer(200, JSON, it.toString().toByteArray()) } ?: Answer(404, TEXT)
    }

    @Synchronized
    private fun enter(tried: String): Answer {
        if (now() < shutUntil) return Answer(429, TEXT)
        if (!MessageDigest.isEqual(tried.filter(Char::isLetterOrDigit).lowercase().toByteArray(), code.lowercase().toByteArray())) {
            if (++wrong >= 5) { wrong = 0; shutUntil = now() + 60_000 }
            return Answer(401, TEXT)
        }
        wrong = 0
        used = now()
        val visitor = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(SecureRandom()::nextBytes))
        if (visitors.size > 20) visitors.clear()
        visitors[visitor] = now()
        return Answer(200, JSON, "{}".toByteArray(), mapOf("Set-Cookie" to "$COOKIE=$visitor; Path=/; HttpOnly; Secure; SameSite=Strict"))
    }

    /** Browsers only jump within a recording if they can ask for parts of it. */
    private fun sound(asked: Asked): Answer {
        val (file, name) = asked.path.removePrefix("/sound/").toLongOrNull()?.let(pages::sound) ?: return Answer(404, TEXT)
        val size = file.length()
        val type = if (file.extension == "wav") "audio/wav" else "audio/mp4"
        val more = mutableMapOf("Accept-Ranges" to "bytes")
        if (asked.query["save"] != null) more["Content-Disposition"] = "attachment; filename*=UTF-8''" + java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")
        val part = Regex("""bytes=(\d*)-(\d*)""").matchEntire(asked.headers["range"].orEmpty())?.destructured
        val (a, b) = part ?: return Answer(200, type, more = more, file = file, count = size)
        val from = if (a.isEmpty()) size - (b.toLongOrNull() ?: 0) else a.toLong()
        val to = if (a.isEmpty() || b.isEmpty()) size - 1 else minOf(b.toLong(), size - 1)
        if (from !in 0 until size || to < from) return Answer(416, TEXT, more = mapOf("Content-Range" to "bytes */$size"))
        more["Content-Range"] = "bytes $from-$to/$size"
        return Answer(206, type, more = more, file = file, from = from, count = to - from + 1)
    }

    companion object {
        const val PORT = 8471
        private const val COOKIE = "noirdialer"
        private const val STAY = 3_600_000L
        private const val TEXT = "text/plain; charset=utf-8"
        private const val JSON = "application/json; charset=utf-8"
        private val HOST = Regex("""(\d{1,3}(\.\d{1,3}){3}|\[[0-9a-fA-F:]+])(:\d{1,5})?""")
        private val STATIC = mapOf("/" to ("index.html" to "text/html; charset=utf-8"), "/page.js" to ("page.js" to "text/javascript; charset=utf-8"), "/page.css" to ("page.css" to "text/css; charset=utf-8"))

        /** Without signs that look alike. */
        fun newCode(): String = SecureRandom().let { luck -> (1..10).map { "abcdefghjkmnpqrstuvwxyz23456789"[luck.nextInt(31)] }.joinToString("") }

        fun addresses(): List<InetAddress> = java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            .flatMap { it.inetAddresses.toList() }.filter { it.address.size == 4 && Addresses.own(it) }
    }
}
