package dev.k80.noir.dialer.send

import java.net.Inet6Address
import java.net.InetAddress

/** Without encryption, recordings and passwords only go to one's own network. */
object Addresses {
    data class Host(val name: String, val port: Int)

    fun host(typed: String, usual: Int): Host {
        val plain = typed.trim().substringAfter("://").substringBefore('/')
        val six = Regex("""\[([0-9A-Fa-f:.]+)](?::(\d{1,5}))?""").matchEntire(plain)
        val name = six?.groupValues?.get(1) ?: plain.substringBefore(':')
        val port = (six?.groupValues?.get(2) ?: plain.substringAfter(':', "")).let { if (it.isEmpty()) usual else it.toIntOrNull() ?: 0 }
        if (name.isEmpty() || name.any { it.isWhitespace() || it == '@' } || port !in 1..65535) throw Refused("$typed ?")
        return Host(name, port)
    }

    fun own(address: InetAddress): Boolean {
        val bytes = address.address
        return address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress ||
            // Private IPv6 networks, and the range that Tailscale uses.
            (address is Inet6Address && bytes[0].toInt() and 0xFE == 0xFC) || (bytes.size == 4 && bytes[0].toInt() == 100 && bytes[1].toInt() and 0xC0 == 0x40)
    }

    fun needOwn(host: String) {
        if (!InetAddress.getAllByName(host).all(::own)) throw Refused("$host: only with encryption")
    }
}
