package dev.k80.noir.dialer.sip

import org.json.JSONObject

enum class SipWay { TLS, TCP, UDP }
enum class SipSound { OFF, TRY, ALWAYS }

/** A line of an internet phone service or of one's own switchboard. */
data class SipAccount(
    val id: Long, val name: String, val user: String, val domain: String, val password: String,
    /** Only if the service has another name for signing in. */
    val login: String = "",
    /** Only if the service wants to be reached somewhere else than at [domain]. */
    val proxy: String = "",
    val way: SipWay = SipWay.TLS, val sound: SipSound = SipSound.TRY,
    /** Stay connected, so that calls come in. Without this the line only calls out. */
    val receive: Boolean = true,
) {
    val identity get() = "sip:${quote(user)}@$domain"
    val server get() = "sip:${proxy.ifEmpty { domain }};transport=${way.name.lowercase()}"

    val problem: Boolean get() = name.isBlank() || user.isBlank() || !HOST.matches(domain) || (proxy.isNotEmpty() && !HOST.matches(proxy)) || password.isEmpty()

    fun json(): String = JSONObject().put("user", user).put("domain", domain).put("password", password).put("login", login).put("proxy", proxy).put("way", way.name).put("sound", sound.name).put("receive", receive).toString()

    /** What has to be called: a whole address, or a number at this service. */
    fun address(called: String) = address(called, domain)

    companion object {
        /** More would only cost battery. */
        const val MOST = 10
        private val HOST = Regex("""(\[[0-9A-Fa-f:.]+]|[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?)(:\d{1,5})?""")

        fun of(id: Long, name: String, json: String): SipAccount = JSONObject(json).run {
            SipAccount(id, name, getString("user"), getString("domain"), getString("password"), optString("login"), optString("proxy"),
                SipWay.entries.firstOrNull { it.name == optString("way") } ?: SipWay.TLS, SipSound.entries.firstOrNull { it.name == optString("sound") } ?: SipSound.TRY, optBoolean("receive", true))
        }

        fun address(called: String, home: String): String {
            val plain = called.trim().removePrefix("sips:").removePrefix("sip:")
            val user = plain.substringBefore('@')
            val domain = plain.substringAfter('@', home)
            require(user.isNotEmpty() && HOST.matches(domain)) { called }
            return "sip:${quote(user)}@$domain"
        }

        /** Signs with a meaning of their own in an address must not come out of a name or number. */
        private fun quote(user: String) = buildString {
            for (byte in user.toByteArray()) {
                val sign = byte.toInt().toChar()
                if (byte > 0 && (sign.isLetterOrDigit() || sign in "-_.!~*'()&=+$,")) append(sign) else append('%').append("%02X".format(byte))
            }
        }

        /** Whether the caller is a normal phone number, so that contacts and lists know it. */
        fun isNumber(user: String) = Regex("""\+?[0-9]{3,20}""").matches(user)
    }
}
