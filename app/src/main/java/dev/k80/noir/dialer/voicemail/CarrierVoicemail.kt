package dev.k80.noir.dialer.voicemail

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Bundle
import android.telecom.PhoneAccountHandle
import android.telephony.CarrierConfigManager
import android.telephony.TelephonyManager
import android.telephony.VisualVoicemailService
import android.telephony.VisualVoicemailSms
import android.telephony.VisualVoicemailSmsFilterSettings
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.agent.Ending
import dev.k80.noir.dialer.agent.Facts
import dev.k80.noir.dialer.agent.Role
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.data.Talk
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.thread
import org.json.JSONObject

/** The voicemail of the carrier in the same list as the messages of the agent, where the carrier offers it by the OMTP standard. */
class CarrierVoicemail(private val context: Context) {
    private val app = PhoneApp.of(context)
    private val phone = context.getSystemService(TelephonyManager::class.java)

    private data class Way(val number: String, val port: Int, val kind: String, val prefix: String, val tls: Int)

    private fun way(sim: PhoneAccountHandle): Way? {
        @SuppressLint("MissingPermission")
        val own = runCatching { phone.createForPhoneAccountHandle(sim)?.carrierConfig }.getOrNull() ?: return null
        val kind = own.getString(CarrierConfigManager.KEY_VVM_TYPE_STRING).orEmpty()
        val number = own.getString(CarrierConfigManager.KEY_VVM_DESTINATION_NUMBER_STRING).orEmpty()
        // Other kinds are private inventions of single carriers.
        if (number.isEmpty() || (kind != TelephonyManager.VVM_TYPE_OMTP && kind != TelephonyManager.VVM_TYPE_CVVM)) return null
        return Way(number, own.getInt(CarrierConfigManager.KEY_VVM_PORT_NUMBER_INT), if (kind == TelephonyManager.VVM_TYPE_CVVM) "CVVM" else "OMTP",
            own.getString(CarrierConfigManager.KEY_VVM_CLIENT_PREFIX_STRING).orEmpty().ifEmpty { "//VVM" }, own.getInt("vvm_ssl_port_number_int"))
    }

    /** Asks the carrier for the box. The answer comes as an SMS that nobody sees. */
    fun begin(sim: PhoneAccountHandle) {
        if (!app.settings.on(Settings.CARRIER_VOICEMAIL)) return
        val manager = phone.createForPhoneAccountHandle(sim) ?: return
        val way = way(sim) ?: return state(context.getString(R.string.carrier_not_supported))
        manager.setVisualVoicemailSmsFilterSettings(VisualVoicemailSmsFilterSettings.Builder().setClientPrefix(way.prefix).build())
        val text = if (way.kind == "CVVM") "Activate:dt=6" else "Activate:pv=11;ct=noir.dialer;pt=${way.port};//VVM"
        manager.sendVisualVoicemailSms(way.number, way.port, text, PendingIntent.getBroadcast(context, 0, android.content.Intent("noir.nothing").setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE))
        state(context.getString(R.string.carrier_asked))
    }

    fun end(sim: PhoneAccountHandle) = runCatching { phone.createForPhoneAccountHandle(sim)?.setVisualVoicemailSmsFilterSettings(null) }

    /** What the carrier says about the box, or that something new is in it. */
    fun told(sms: VisualVoicemailSms) {
        if (!app.settings.on(Settings.CARRIER_VOICEMAIL)) return
        val fields: Bundle = sms.fields
        if (sms.prefix.equals("STATUS", true)) {
            val rc = fields.getString("rc")
            if (rc != null && rc != "0") return state(context.getString(R.string.carrier_refused, rc))
            val host = fields.getString("srv").orEmpty().removePrefix("1:").removePrefix("2:")
            val user = fields.getString("u").orEmpty()
            val password = fields.getString("pw").orEmpty()
            if (host.isEmpty() || user.isEmpty()) return state(context.getString(R.string.carrier_refused, fields.getString("st").orEmpty()))
            app.settings.set(BOX + sms.phoneAccountHandle.id, app.vault.seal(JSONObject().put("host", host).put("port", fields.getString("ipt")?.toIntOrNull() ?: 143).put("user", user).put("password", password).put("tls", way(sms.phoneAccountHandle)?.tls ?: 0).toString()))
        }
        plan(true)
    }

    fun plan(now: Boolean) {
        val jobs = context.getSystemService(JobScheduler::class.java)
        if (!app.settings.on(Settings.CARRIER_VOICEMAIL)) { jobs.cancel(DAILY); return }
        val place = ComponentName(context, VoicemailJob::class.java)
        if (now) jobs.schedule(JobInfo.Builder(NOW, place).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setBackoffCriteria(60_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL).build())
        if (jobs.getPendingJob(DAILY) == null) jobs.schedule(JobInfo.Builder(DAILY, place).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(12 * 3_600_000L).setPersisted(true).build())
    }

    /** Answers whether every box could be read. */
    @SuppressLint("MissingPermission")
    fun sync(): Boolean {
        val sims = app.settings.keys(BOX)
        return sims.map { key ->
            val box = app.vault.open(app.settings.text(key))?.let(::JSONObject) ?: return@map true
            runCatching { mobile { net -> read(box, key.removePrefix(BOX), net) } }.onSuccess { state(context.getString(R.string.carrier_works)) }.onFailure { state(it.message ?: it.javaClass.simpleName) }.isSuccess
        }.all { it }
    }

    /** Carriers only let their own network to the box. */
    private fun <T> mobile(work: (Network) -> T): T {
        val net = context.getSystemService(ConnectivityManager::class.java)
        val found = CompletableFuture<Network>()
        val watch = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { found.complete(network) }
            override fun onUnavailable() { found.completeExceptionally(IOException(context.getString(R.string.carrier_no_mobile))) }
        }
        net.requestNetwork(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), watch, 30_000)
        try { return work(found.get(35, TimeUnit.SECONDS)) } catch (wrong: java.util.concurrent.ExecutionException) { throw wrong.cause ?: wrong } finally { net.unregisterNetworkCallback(watch) }
    }

    private fun connect(box: JSONObject, net: Network): Socket {
        val host = box.getString("host")
        val tls = box.optInt("tls")
        val plain = net.socketFactory.createSocket().apply { soTimeout = 60_000; connect(InetSocketAddress(net.getByName(host), if (tls > 0) tls else box.getInt("port")), 20_000) }
        if (tls <= 0) return plain
        return ((SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(plain, host, tls, true) as SSLSocket).apply { sslParameters = sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }; startHandshake() }
    }

    private fun read(box: JSONObject, sim: String, net: Network) = VoicemailBox(connect(box, net), box.getString("host")).use { server ->
        server.open(box.getString("user"), box.getString("password"))
        val there = server.messages()
        val known = app.data.voicemails(sim)
        val talks = app.data.talks().associateBy { it.id }
        // What the user has deleted here goes away at the carrier, too.
        val gone = known.filter { (uid, talk) -> talk !in talks && there.any { it.uid == uid } }.keys
        server.delete(gone)
        app.data.forgetVoicemails(sim, known.keys - there.map { it.uid }.toSet() + gone)
        for ((uid, talk) in known) if (talks[talk]?.read == true && there.any { it.uid == uid && !it.read }) server.seen(uid)
        for (message in there.filter { it.uid !in known }) {
            val sound = server.sound(message.uid)
            val file = sound?.let { File(app.recorder.folder, "carrier_" + sim.hashCode().toUInt().toString(16) + "_${message.uid}." + if ("wav" in it.kind) "wav" else if ("amr" in it.kind) "amr" else "m4a").apply { writeBytes(it.data) } }
            val talk = Talk(0, message.number, app.people.label(message.number) ?: message.number, message.at, Role.VOICEMAIL, Ending.CARRIER, Facts(), "", file?.name.orEmpty(), message.read)
            val id = app.data.save(talk)
            app.data.voicemail(sim, message.uid, id)
            if (!message.read) app.notifier.message(talk.copy(id = id))
        }
    }

    private fun state(text: String) = app.settings.set(STATE, text)

    companion object {
        const val STATE = "carrier_state"
        private const val BOX = "carrier_box_"
        private const val NOW = 4
        private const val DAILY = 5
    }
}

/** Android tells the phone app here when a SIM is ready and when the carrier has news. */
class VoicemailService : VisualVoicemailService() {
    private fun work(task: VisualVoicemailTask, act: (CarrierVoicemail) -> Unit) { thread(name = "voicemail") { runCatching { act(PhoneApp.of(this).carrier) }; task.finish() } }

    override fun onCellServiceConnected(task: VisualVoicemailTask, sim: PhoneAccountHandle) = work(task) { it.begin(sim) }
    override fun onSmsReceived(task: VisualVoicemailTask, sms: VisualVoicemailSms) = work(task) { it.told(sms) }
    override fun onSimRemoved(task: VisualVoicemailTask, sim: PhoneAccountHandle) = work(task) { it.end(sim) }
    override fun onStopped(task: VisualVoicemailTask) = Unit
}

class VoicemailJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        thread(name = "voicemail") { val good = runCatching { PhoneApp.of(this).carrier.sync() }.getOrDefault(false); jobFinished(params, !good && params.jobId == 4) }
        return true
    }

    override fun onStopJob(params: JobParameters) = true
}
