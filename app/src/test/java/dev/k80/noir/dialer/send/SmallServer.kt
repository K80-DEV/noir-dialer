package dev.k80.noir.dialer.send

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import org.junit.After

/** What the tests of the senders share: a file to send, and servers on this computer. */
abstract class SmallServer {
    protected val open = CopyOnWriteArrayList<AutoCloseable>()
    protected val sound = ByteArray(200_000) { (it * 31 % 251).toByte() }
    protected val file = File.createTempFile("call", ".m4a").apply { writeBytes(sound); deleteOnExit() }
    protected val parcel = Parcel(file, "2026-01-02_in_Zoë.m4a", "audio/mp4", mapOf("number" to "+15550100123", "name" to "Zoë"))

    @After fun close() { open.forEach { runCatching { it.close() } }; file.delete() }

    protected fun server(work: (Socket) -> Unit): Int {
        val door = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1")).also { open += it }
        thread(isDaemon = true) { while (true) { val got = runCatching { door.accept() }.getOrNull() ?: break; open += got; thread(isDaemon = true) { runCatching { work(got) }.onFailure { if (it !is java.net.SocketException) it.printStackTrace() }; got.close() } } }
        return door.localPort
    }

    protected fun InputStream.line(): String { val out = ByteArrayOutputStream(); while (true) { val c = read(); if (c < 0 || c == 10) return out.toString("UTF-8").trimEnd('\r'); out.write(c) } }

    protected fun target(kind: Kind, vararg values: Pair<String, String>) = Target(1, kind, "x", mapOf(*values), true)
}
