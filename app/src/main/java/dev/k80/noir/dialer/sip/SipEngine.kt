package dev.k80.noir.dialer.sip

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.net.Uri
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import dev.k80.noir.dialer.PhoneApp
import java.io.File
import java.security.KeyStore
import java.util.Base64
import org.json.JSONObject
import org.linphone.core.Account
import org.linphone.core.Call
import org.linphone.core.CallParams
import org.linphone.core.Core
import org.linphone.core.CoreListenerStub
import org.linphone.core.Event
import org.linphone.core.Factory
import org.linphone.core.LogCollectionState
import org.linphone.core.MediaEncryption
import org.linphone.core.MessageWaitingIndication
import org.linphone.core.Reason
import org.linphone.core.RegistrationState
import org.linphone.core.TransportType

/**
 * Talks SIP with the library of Linphone. It lives in a process of its own, so that whatever goes wrong here never takes a normal call along.
 * Everything runs on the main thread of that process, as the library wants it.
 */
@SuppressLint("StaticFieldLeak")
object SipEngine {
    private var core: Core? = null
    private var accounts = emptyMap<Long, SipAccount>()
    private val lines = HashMap<Long, Account>()
    private val calls = HashMap<String, Call>()
    private lateinit var context: Context

    /** True only while the user calls somebody. */
    private var inviting = false

    /** Whether the service that waits for calls wants the connection to stay. */
    var keep = false

    var listener: (Call, Call.State) -> Unit = { _, _ -> }

    fun start(at: Context): Core {
        core?.let { return it }
        context = at.applicationContext
        val factory = Factory.instance()
        // Its log would carry numbers and addresses.
        factory.enableLogCollection(LogCollectionState.Disabled)
        factory.enableLogcatLogs(false)
        // Nothing is written to a file: the passwords stay sealed in the app's own data.
        val made = factory.createCore(null, null, context)
        made.config.run {
            // Ringing, the way of the sound and its focus are Android's business, as with every other call.
            setInt("audio", "android_disable_audio_route_changes", 1)
            setInt("audio", "android_disable_audio_focus_requests", 1)
            setInt("sip", "guess_hostname", 1)
        }
        val audioPreferences = context.getSharedPreferences("sip_microphone", Context.MODE_PRIVATE)
        if (audioPreferences.contains("noise_suppression")) {
            made.isNoiseSuppressionEnabled = audioPreferences.getBoolean("noise_suppression", false)
        }
        made.isNativeRingingEnabled = false
        made.ring = null
        made.isVibrationOnIncomingCallEnabled = false
        made.isVideoCaptureEnabled = false
        made.isVideoDisplayEnabled = false
        made.setUserAgent("NOIR Dialer", null)
        made.maxCalls = 4
        made.isKeepAliveEnabled = true
        made.disableChat(Reason.NotImplemented)
        made.isAutoIterateEnabled = true
        made.setRootCaData(authorities())
        // Only connections that go out. Nobody can call this phone directly, without the service in between.
        made.transports = factory.createTransports().apply { udpPort = -1; tcpPort = -2; tlsPort = -2 }
        made.addListener(events)
        core = made
        load()
        made.start()
        return made
    }

    private fun authorities(): String {
        val store = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        val lines = Base64.getMimeEncoder(64, "\n".toByteArray())
        return store.aliases().toList().mapNotNull(store::getCertificate).joinToString("\n") { "-----BEGIN CERTIFICATE-----\n" + lines.encodeToString(it.encoded) + "\n-----END CERTIFICATE-----" } + "\n"
    }

    fun suppressNoise(enabled: Boolean) {
        val active = core ?: return
        active.isNoiseSuppressionEnabled = enabled
        context.getSharedPreferences("sip_microphone", Context.MODE_PRIVATE)
            .edit().putBoolean("noise_suppression", enabled).apply()
    }

    /** Reads the lines again after they were changed. */
    fun load() {
        val core = core ?: return
        val app = PhoneApp.of(context)
        val wanted = app.data.sips(app.vault).filter { !it.problem }.associateBy { it.id }
        for ((id, line) in lines.toMap()) if (wanted[id] != accounts[id]) { core.removeAccount(line); lines.remove(id) }
        core.clearAllAuthInfo()
        for (account in wanted.values) {
            core.addAuthInfo(Factory.instance().createAuthInfo(account.user, account.login.ifEmpty { null }, account.password, null, null, account.domain.substringBefore(':').takeIf { !it.startsWith("[") }))
            if (account.id in lines) continue
            val identity = Factory.instance().createAddress(account.identity) ?: continue
            val params = core.createAccountParams().apply {
                identityAddress = identity
                serverAddress = Factory.instance().createAddress(account.server)
                transport = when (account.way) { SipWay.TLS -> TransportType.Tls; SipWay.TCP -> TransportType.Tcp; SipWay.UDP -> TransportType.Udp }
                expires = 600
                isRegisterEnabled = account.receive
                if (account.receive) mwiServerAddress = identity
                // Every call goes through the service that was entered, never past it.
                isOutboundProxyEnabled = true
            }
            val line = core.createAccount(params)
            core.addAccount(line)
            lines[account.id] = line
        }
        accounts = wanted
        SipState.clean(context, wanted.keys)
    }

    fun stopIfIdle() {
        if (keep || calls.isNotEmpty()) return
        val done = core ?: return
        core = null
        done.removeListener(events)
        done.stop()
        lines.clear()
        accounts = emptyMap()
    }

    private fun id(line: Account?) = lines.entries.firstOrNull { it.value == line }?.key

    fun call(id: String) = calls[id]

    fun prepare(params: CallParams, file: File) {
        params.isVideoEnabled = false
        params.recordFile = file.path
    }

    /** Null if the line is gone or the address makes no sense. */
    fun invite(account: Long, called: String, file: File): Pair<String, Call>? {
        val core = core ?: return null
        val own = accounts[account] ?: return null
        val address = runCatching { Factory.instance().createAddress(own.address(called)) }.getOrNull() ?: return null
        val params = core.createCallParams(null) ?: return null
        prepare(params, file)
        params.account = lines[account]
        params.mediaEncryption = if (own.sound == SipSound.OFF || (own.sound == SipSound.TRY && own.way != SipWay.TLS)) MediaEncryption.None else MediaEncryption.SRTP
        inviting = true
        val call = try { core.inviteAddressWithParams(address, params) } finally { inviting = false } ?: return null
        val id = java.util.UUID.randomUUID().toString()
        calls[id] = call
        return id to call
    }

    /** Whether the talk may go on without encryption, if the line wants it always. */
    fun safe(call: Call): Boolean {
        val own = accounts[id(call.params.account)] ?: return true
        return own.sound != SipSound.ALWAYS || call.currentParams.mediaEncryption != MediaEncryption.None
    }

    private val events = object : CoreListenerStub() {
        override fun onCallStateChanged(core: Core, call: Call, state: Call.State, message: String) {
            if (state == Call.State.IncomingReceived) return offer(call)
            // The other side may ask the phone to call somewhere else. That could be an expensive number, so only the user starts calls.
            if (state == Call.State.OutgoingInit && !inviting) { call.terminate(); return }
            listener(call, state)
            if (state == Call.State.End || state == Call.State.Error || state == Call.State.Released) {
                calls.entries.removeAll { it.value == call }
                if (state == Call.State.Released) android.os.Handler(android.os.Looper.getMainLooper()).post(::stopIfIdle)
            }
        }

        override fun onAccountRegistrationStateChanged(core: Core, account: Account, state: RegistrationState, message: String) {
            val id = id(account) ?: return
            SipState.put(context, id, when (state) {
                RegistrationState.Ok -> SipState.READY
                RegistrationState.Failed -> message.ifEmpty { "?" }
                RegistrationState.Progress, RegistrationState.Refreshing -> SipState.WAITS
                else -> SipState.OFF
            })
        }

        override fun onMessageWaitingIndicationChanged(core: Core, event: Event, waiting: MessageWaitingIndication) {
            val id = accounts.values.firstOrNull { it.user == waiting.accountAddress?.username }?.id ?: accounts.keys.singleOrNull() ?: return
            val count = if (waiting.hasMessageWaiting()) maxOf(1, waiting.summaries.sumOf { it.nbNew + it.nbNewUrgent }) else 0
            SipState.voicemail(context, id, accounts.getValue(id).name, count)
        }
    }

    /** Hands an incoming call to Android, which asks the block lists and lets it ring like any other. */
    @SuppressLint("MissingPermission")
    private fun offer(call: Call) {
        val account = id(call.params.account ?: call.remoteParams?.account) ?: accounts.entries.firstOrNull { it.value.user == call.toAddress.username }?.key ?: run { call.decline(Reason.NotFound); return }
        val id = java.util.UUID.randomUUID().toString()
        calls[id] = call
        val from = call.remoteAddress
        val user = from.username.orEmpty()
        val shown = when {
            user.isEmpty() || user.equals("anonymous", true) -> null
            SipAccount.isNumber(user) -> Uri.fromParts(PhoneAccount.SCHEME_TEL, user, null)
            else -> Uri.fromParts(PhoneAccount.SCHEME_SIP, "$user@${from.domain}", null)
        }
        val extras = Bundle().apply {
            shown?.let { putParcelable(TelecomManager.EXTRA_INCOMING_CALL_ADDRESS, it) }
            putBundle(TelecomManager.EXTRA_INCOMING_CALL_EXTRAS, Bundle().apply { putString(CALL, id); putString(NAME, from.displayName) })
        }
        runCatching { context.getSystemService(TelecomManager::class.java).addNewIncomingCall(SipLines.handle(context, account), extras) }.onFailure {
            // The user has not turned the line on in Android's own list yet.
            calls.remove(id)
            call.decline(Reason.TemporarilyUnavailable)
            SipState.put(context, account, SipState.NOT_ALLOWED)
        }
    }

    const val CALL = "noir.call"
    const val NAME = "noir.name"
}

/** The lines as Android knows them. */
object SipLines {
    fun handle(context: Context, id: Long) = PhoneAccountHandle(android.content.ComponentName(context, SipConnections::class.java), "sip$id")
    fun id(handle: PhoneAccountHandle?) = handle?.id?.removePrefix("sip")?.toLongOrNull()
    fun own(context: Context, handle: PhoneAccountHandle?) = handle?.componentName == android.content.ComponentName(context, SipConnections::class.java)

    /** Registers what is new and takes away what is gone. */
    @SuppressLint("MissingPermission")
    fun register(context: Context, accounts: List<SipAccount>) {
        val telecom = context.getSystemService(TelecomManager::class.java)
        val wanted = accounts.associateBy { handle(context, it.id) }
        val before = PhoneApp.of(context).settings
        for (old in before.list(KNOWN).mapNotNull { it.toLongOrNull() }.map { handle(context, it) }) if (old !in wanted) runCatching { telecom.unregisterPhoneAccount(old) }
        for ((handle, account) in wanted) telecom.registerPhoneAccount(PhoneAccount.builder(handle, account.name).setAddress(Uri.fromParts(PhoneAccount.SCHEME_SIP, "${account.user}@${account.domain}", null))
            .setCapabilities(PhoneAccount.CAPABILITY_CALL_PROVIDER).setSupportedUriSchemes(listOf(PhoneAccount.SCHEME_TEL, PhoneAccount.SCHEME_SIP)).setShortDescription("SIP").build())
        before.set(KNOWN, accounts.map { "${it.id}" })
    }

    private const val KNOWN = "sip_known"
}

/** How the lines are doing. Written by the process of SIP, read by the pages. */
object SipState {
    const val READY = "ready"
    const val WAITS = "waits"
    const val OFF = "off"
    const val NOT_ALLOWED = "not allowed"

    data class Line(val state: String, val messages: Int)

    private fun file(context: Context) = File(context.filesDir, "sip_state.json")
    private fun all(context: Context) = runCatching { JSONObject(file(context).readText()) }.getOrDefault(JSONObject())

    fun read(context: Context): Map<Long, Line> = all(context).let { all -> all.keys().asSequence().mapNotNull { key -> key.toLongOrNull()?.let { it to all.getJSONObject(key).run { Line(optString("state"), optInt("messages")) } } }.toMap() }

    @Synchronized
    private fun change(context: Context, work: (JSONObject) -> Unit) {
        val part = File(context.filesDir, "sip_state.part")
        part.writeText(all(context).also(work).toString())
        part.renameTo(file(context))
    }

    fun put(context: Context, id: Long, state: String) = change(context) { it.put("$id", (it.optJSONObject("$id") ?: JSONObject()).put("state", state)) }
    fun clean(context: Context, ids: Set<Long>) = change(context) { all -> all.keys().asSequence().toList().filter { it.toLongOrNull() !in ids }.forEach(all::remove) }

    fun voicemail(context: Context, id: Long, name: String, count: Int) {
        val before = read(context)[id]?.messages ?: 0
        change(context) { it.put("$id", (it.optJSONObject("$id") ?: JSONObject()).put("messages", count)) }
        PhoneApp.of(context).notifier.voicemail(id, name, count, count > before)
    }
}
