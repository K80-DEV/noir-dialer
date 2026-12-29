package dev.k80.noir.dialer.send

import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * Signs in with the browser. The browser comes back to this phone itself, so no server in between sees anything.
 * Another app that caught the answer could do nothing with it, because it lacks [proof].
 */
class CloudLogin(private val target: Target) : AutoCloseable {
    private val proof = word(48)
    private val state = word(16)
    private val door = ServerSocket(PORT, 5, InetAddress.getByName("127.0.0.1"))

    val address: String = Cloud.of(target.kind).let { cloud ->
        cloud.ask.toHttpUrl().newBuilder().addQueryParameter("client_id", target[Field.APP_ID]).addQueryParameter("response_type", "code").addQueryParameter("redirect_uri", BACK)
            .addQueryParameter("state", state).addQueryParameter("code_challenge", encode(MessageDigest.getInstance("SHA-256").digest(proof.toByteArray()))).addQueryParameter("code_challenge_method", "S256")
            .apply { if (cloud.scope.isNotEmpty()) addQueryParameter("scope", cloud.scope); cloud.more.forEach { (key, value) -> addQueryParameter(key, value) } }.build().toString()
    }

    /** Waits for the browser, at most five minutes. Answers the sign-in. */
    fun finish(sender: CloudSender, done: String): Map<String, String> {
        val until = System.currentTimeMillis() + 300_000
        while (true) {
            door.soTimeout = (until - System.currentTimeMillis()).toInt().coerceAtLeast(1)
            val asked = try { door.accept() } catch (_: SocketTimeoutException) { throw Refused("The browser did not come back") }
            val answer = runCatching {
                asked.use { open ->
                    open.soTimeout = 5_000
                    val line = open.getInputStream().bufferedReader().readLine().orEmpty()
                    val text = done.toByteArray()
                    open.getOutputStream().run {
                        write("HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${text.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(text)
                        flush()
                    }
                    read(line)
                }
            }.getOrNull() ?: continue
            // Anything else that knocks here, such as the browser's question for an icon, is not the answer.
            if (answer["state"] != state) continue
            val code = answer["code"] ?: throw Refused(answer["error_description"] ?: answer["error"] ?: "?")
            return sender.token(target, mapOf("grant_type" to "authorization_code", "code" to code, "redirect_uri" to BACK, "code_verifier" to proof))
        }
    }

    override fun close() = door.close()

    companion object {
        const val PORT = 52741
        const val BACK = "http://localhost:$PORT/"

        private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        private fun word(size: Int) = encode(ByteArray(size).also(SecureRandom()::nextBytes))

        /** What a request line such as `GET /?code=1&state=2 HTTP/1.1` carries. */
        fun read(line: String): Map<String, String> = line.split(' ').getOrElse(1) { "" }.substringAfter('?', "").split('&').filter { '=' in it }
            .associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
    }
}
