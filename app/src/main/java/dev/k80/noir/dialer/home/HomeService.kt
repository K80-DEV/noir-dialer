package dev.k80.noir.dialer.home

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.telecom.Call
import dev.k80.noir.dialer.MainActivity
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.call.Calls
import dev.k80.noir.dialer.call.Dialer
import dev.k80.noir.dialer.data.CallLogs
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.record.Recordings
import dev.k80.noir.dialer.send.Uploads
import java.math.BigInteger
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.time.ZoneId
import java.util.Date
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.security.auth.x500.X500Principal
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Shows the phone on a page in the own network, encrypted, until it is turned off or nobody has used it for an hour. */
class HomeService : Service() {
    data class State(val code: String, val addresses: List<String>, val key: String, val problem: String = "")

    private var server: HomeServer? = null
    private val hand = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        if (intent?.action == STOP) { stopSelf(); return START_NOT_STICKY }
        show()
        if (server == null) thread(name = "home start") {
            runCatching {
                val certificate = Key.certificate()
                val code = HomeServer.newCode()
                val made = HomeServer(Key.door(), code, Pages(this), here = { !mobile(it) })
                val shown = State(code, HomeServer.addresses().filterNot(::mobile).map { "https://${it.hostAddress}:${HomeServer.PORT}" }, MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString(":") { "%02X".format(it) })
                hand.post { if (state.value == null) { made.close(); stopSelf() } else { server = made; state.value = shown } }
            }.onFailure { state.value = State("", emptyList(), "", it.message ?: it.javaClass.simpleName); hand.post { stopSelf() } }
        }
        hand.removeCallbacksAndMessages(IDLE)
        look()
        // After a crash it stays off. A new start would need a new code anyway.
        return START_NOT_STICKY
    }

    /** Neighbours in the network of the carrier are strangers, even if their addresses look private. */
    private fun mobile(address: java.net.InetAddress): Boolean {
        val net = getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        return net.allNetworks.any { net.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true && net.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != true &&
            net.getLinkProperties(it)?.linkAddresses.orEmpty().any { own -> own.address == address } }
    }

    private fun look() { hand.postAtTime({ if (server?.let { System.currentTimeMillis() - it.used > 3_600_000 } == true) stopSelf() else look() }, IDLE, android.os.SystemClock.uptimeMillis() + 60_000) }

    private fun show() {
        val notes = getSystemService(NotificationManager::class.java)
        notes.createNotificationChannel(NotificationChannel("home", getString(R.string.home_page), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 0, Intent(this, HomeService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val note = Notification.Builder(this, "home").setSmallIcon(R.drawable.ic_call).setContentTitle(getString(R.string.home_running)).setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.turn_off), stop).build()).build()
        if (state.value == null) state.value = State("", emptyList(), "")
        if (Build.VERSION.SDK_INT >= 34) startForeground(9, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(9, note)
    }

    override fun onDestroy() {
        hand.removeCallbacksAndMessages(null)
        server?.close()
        server = null
        if (state.value?.problem.isNullOrEmpty()) state.value = null
    }

    companion object {
        private const val STOP = "stop"
        private val IDLE = Any()

        /** Null while it is off. */
        val state = MutableStateFlow<State?>(null)

        fun start(context: Context) { state.value = null; context.startForegroundService(Intent(context, HomeService::class.java)) }
        fun stop(context: Context) { state.value = null; context.stopService(Intent(context, HomeService::class.java)) }
    }

    /** The certificate is made on this phone, and its key never leaves the key store. */
    private object Key {
        const val NAME = "noir dialer page"

        fun certificate(): X509Certificate {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            // Browsers refuse one that has run out.
            (store.getCertificate(NAME) as? X509Certificate)?.takeIf { it.notAfter.time > System.currentTimeMillis() + 30L * 86_400_000 }?.let { return it }
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
                initialize(KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY).setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                    .setCertificateSubject(X500Principal("CN=NOIR Dialer")).setCertificateSerialNumber(BigInteger(64, java.security.SecureRandom()))
                    .setCertificateNotBefore(Date(System.currentTimeMillis() - 86_400_000)).setCertificateNotAfter(Date(System.currentTimeMillis() + 800L * 86_400_000)).build())
                generateKeyPair()
            }
            return store.getCertificate(NAME) as X509Certificate
        }

        fun door(): ServerSocket {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val manager = object : X509ExtendedKeyManager() {
                override fun chooseServerAlias(type: String?, issuers: Array<Principal>?, socket: Socket?) = if (type == null || type.startsWith("EC")) NAME else null
                override fun chooseEngineServerAlias(type: String?, issuers: Array<Principal>?, engine: SSLEngine?) = chooseServerAlias(type, issuers, null)
                override fun getServerAliases(type: String?, issuers: Array<Principal>?) = arrayOf(NAME)
                override fun getClientAliases(type: String?, issuers: Array<Principal>?): Array<String>? = null
                override fun chooseClientAlias(types: Array<String>?, issuers: Array<Principal>?, socket: Socket?): String? = null
                override fun getCertificateChain(alias: String?) = arrayOf(store.getCertificate(NAME) as X509Certificate)
                override fun getPrivateKey(alias: String?) = store.getKey(NAME, null) as PrivateKey
            }
            return SSLContext.getInstance("TLS").apply { init(arrayOf(manager), null, null) }.serverSocketFactory.createServerSocket(HomeServer.PORT)
        }
    }
}

/** What the page shows. It is read freshly every time. */
class Pages(private val context: Context) : HomePages {
    private val app = PhoneApp.of(context)

    override fun asset(name: String) = runCatching { context.assets.open("home/$name").use { it.readBytes() } }.getOrNull()

    override fun sound(id: Long) = app.data.recordings().firstOrNull { it.id == id }?.let { Recordings(context).run { if (file(it).isFile) runCatching { readable(it) }.getOrNull() else null }?.let { file -> file to Uploads.name(it, ZoneId.systemDefault()) } }

    override fun read(path: String, query: Map<String, String>): Any? = when (path) {
        "about" -> JSONObject().put("act", app.settings.on(Settings.HOME_ACT)).put("words", JSONObject(WORDS.associate { (key, text) -> key to context.getString(text) }))
        "live" -> JSONArray(Calls.all.value.filter { !it.over }.map { JSONObject().put("id", it.id).put("number", it.number).put("name", it.name).put("state", if (it.ringing) "ringing" else if (it.held) "held" else if (it.state == Call.STATE_ACTIVE) "active" else "dialing").put("since", it.since) })
        "log" -> JSONArray(CallLogs(context).all(app.data, 1000).map { JSONObject().put("number", it.number).put("name", it.name.ifEmpty { app.data.tag(it.number).orEmpty() }).put("type", it.type).put("at", it.at).put("seconds", it.seconds).put("app", it.app) })
        "contacts" -> JSONArray(app.people.all().map { JSONObject().put("name", it.name).put("number", it.number) })
        "recordings" -> JSONArray(app.data.recordings().map { JSONObject().put("id", it.id).put("number", it.number).put("name", it.name).put("in", it.incoming).put("at", it.started).put("seconds", it.millis / 1000).put("app", it.app).put("note", it.note).put("text", it.transcript) })
        "messages" -> JSONArray(app.data.talks().map { JSONObject().put("number", it.number).put("name", it.facts.name.ifEmpty { it.name }).put("at", it.at).put("message", it.facts.message.ifEmpty { it.facts.reason }).put("text", it.text) })
        else -> null
    }

    override fun act(path: String, asked: JSONObject): Boolean {
        if (!app.settings.on(Settings.HOME_ACT)) return false
        val main = Handler(Looper.getMainLooper())
        when (path) {
            "call" -> main.post { Dialer(context).call(asked.optString("number")) }
            "answer", "hangup" -> {
                val call = Calls.all.value.firstOrNull { it.id == asked.optInt("id", -1) && !it.over } ?: return false
                main.post { if (path == "answer") Calls.answer(call) else Calls.hangUp(call) }
            }
            else -> return false
        }
        return true
    }

    private companion object {
        val WORDS = listOf("log" to R.string.recents, "contacts" to R.string.contacts, "recordings" to R.string.recordings, "messages" to R.string.messages, "search" to R.string.search, "call" to R.string.call, "answer" to R.string.answer,
            "hangup" to R.string.hang_up, "save" to R.string.save, "leave" to R.string.home_leave, "none" to R.string.home_nothing, "hidden" to R.string.hidden_number, "incoming" to R.string.incoming, "outgoing" to R.string.outgoing, "missed" to R.string.missed)
    }
}
