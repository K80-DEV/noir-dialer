package dev.k80.noir.dialer.sip

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import dev.k80.noir.dialer.MainActivity
import dev.k80.noir.dialer.R
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import org.linphone.core.Call
import org.linphone.core.Factory
import org.linphone.core.Reason

/** Puts SIP calls between the normal ones: the same screen, log, block lists and choice of the line. */
class SipConnections : ConnectionService() {
    private val open = HashMap<Call, Line>()

    override fun onCreate() {
        super.onCreate()
        SipEngine.listener = { call, state -> open[call]?.changed(state) }
    }

    private fun file() = File(File(filesDir, "recordings").apply { mkdirs() }, DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss").format(LocalDateTime.now()) + "_s${(1000..9999).random()}.wav")

    override fun onCreateOutgoingConnection(manager: PhoneAccountHandle?, request: ConnectionRequest): Connection {
        val called = request.address?.schemeSpecificPart.orEmpty()
        // Emergency calls need the network that knows where the phone is.
        if (runCatching { getSystemService(TelephonyManager::class.java).isEmergencyNumber(called) }.getOrDefault(false)) return failed(DisconnectCause.ERROR)
        val file = file()
        SipEngine.start(this)
        val (_, call) = SipLines.id(request.accountHandle)?.let { SipEngine.invite(it, called, file) } ?: return failed(DisconnectCause.ERROR)
        return Line(call, file).apply {
            setAddress(request.address, TelecomManager.PRESENTATION_ALLOWED)
            setInitialized()
            setDialing()
            open[call] = this
        }
    }

    override fun onCreateIncomingConnection(manager: PhoneAccountHandle?, request: ConnectionRequest): Connection {
        val extras = request.extras?.getBundle(TelecomManager.EXTRA_INCOMING_CALL_EXTRAS) ?: request.extras
        val call = extras?.getString(SipEngine.CALL)?.let(SipEngine::call) ?: return failed(DisconnectCause.MISSED)
        return Line(call, file()).apply {
            val address: Uri? = request.address
            setAddress(address, if (address == null) TelecomManager.PRESENTATION_RESTRICTED else TelecomManager.PRESENTATION_ALLOWED)
            extras.getString(SipEngine.NAME)?.takeIf { it.isNotBlank() }?.let { setCallerDisplayName(it.take(100), TelecomManager.PRESENTATION_ALLOWED) }
            setInitialized()
            setRinging()
            open[call] = this
        }
    }

    /** For example during an emergency call. */
    override fun onCreateIncomingConnectionFailed(manager: PhoneAccountHandle?, request: ConnectionRequest?) {
        request?.extras?.let { it.getBundle(TelecomManager.EXTRA_INCOMING_CALL_EXTRAS) ?: it }?.getString(SipEngine.CALL)?.let(SipEngine::call)?.decline(Reason.Busy)
    }

    private fun failed(cause: Int) = Connection.createFailedConnection(DisconnectCause(cause))

    override fun onUnbind(intent: Intent?): Boolean { SipEngine.stopIfIdle(); return super.onUnbind(intent) }

    private inner class Line(private val call: Call, val file: File) : Connection() {
        private var ended = false

        private fun publishMicSettings() {
            val core = SipEngine.start(this@SipConnections)
            putExtras(Bundle().apply {
                putBoolean(ECHO_LIMITER, call.isEchoLimiterEnabled)
                putBoolean(NOISE_SUPPRESSION, core.isNoiseSuppressionEnabled)
            })
        }

        init {
            audioModeIsVoip = true
            connectionCapabilities = CAPABILITY_HOLD or CAPABILITY_SUPPORT_HOLD or CAPABILITY_MUTE
            putExtras(Bundle().apply { putString(FILE, file.name) })
        }

        fun changed(state: Call.State) {
            when (state) {
                Call.State.OutgoingRinging -> setDialing()
                Call.State.Connected, Call.State.StreamsRunning -> {
                    if (state == Call.State.StreamsRunning && !SipEngine.safe(call)) { call.terminate(); return }
                    if (state == Call.State.StreamsRunning) publishMicSettings()
                    setActive()
                }
                Call.State.Paused -> setOnHold()
                Call.State.Error, Call.State.End -> over(when (call.reason) {
                    Reason.Busy -> DisconnectCause.BUSY
                    Reason.Declined, Reason.DoNotDisturb -> DisconnectCause.REJECTED
                    Reason.None, Reason.NotAnswered, null -> if (state == Call.State.Error) DisconnectCause.ERROR else if (getState() == STATE_RINGING) DisconnectCause.MISSED else DisconnectCause.REMOTE
                    else -> DisconnectCause.ERROR
                }, call.errorInfo.phrase.orEmpty())
                else -> Unit
            }
        }

        private fun over(cause: Int, text: String = "") {
            if (ended) return
            ended = true
            open.remove(call)
            setDisconnected(DisconnectCause(cause, text.take(100), null, text.take(100)))
            destroy()
        }

        override fun onAnswer() {
            val params = SipEngine.start(this@SipConnections).createCallParams(call)
            if (params == null) { call.accept(); return }
            SipEngine.prepare(params, file)
            call.acceptWithParams(params)
        }

        override fun onReject() { call.decline(Reason.Declined); over(DisconnectCause.REJECTED) }
        override fun onDisconnect() { call.terminate(); over(DisconnectCause.LOCAL) }
        override fun onAbort() = onDisconnect()
        override fun onHold() { call.pause() }
        override fun onUnhold() { call.resume() }
        override fun onPlayDtmfTone(sign: Char) { call.sendDtmf(sign) }

        @Deprecated("Needed below Android 14")
        override fun onCallAudioStateChanged(state: android.telecom.CallAudioState?) { call.microphoneMuted = state?.isMuted == true }

        override fun onMuteStateChanged(isMuted: Boolean) { call.microphoneMuted = isMuted }

        override fun onCallEvent(event: String?, extras: Bundle?) {
            when (event) {
                ECHO_LIMITER -> if (state == STATE_ACTIVE && extras != null) {
                    call.isEchoLimiterEnabled = extras.getBoolean("on")
                    publishMicSettings()
                }
                NOISE_SUPPRESSION -> if (state == STATE_ACTIVE && extras != null) {
                    SipEngine.suppressNoise(extras.getBoolean("on"))
                    publishMicSettings()
                }
                RECORD -> if (extras?.getBoolean("on") == true) call.startRecording() else call.stopRecording()
                TRANSFER -> runCatching { Factory.instance().createAddress(SipAccount.address(extras?.getString("to").orEmpty(), call.remoteAddress.domain.orEmpty())) }.getOrNull()?.let(call::transferTo)
                JOIN -> {
                    val target = extras?.getString(FILE) ?: return
                    open.entries.singleOrNull { (other, line) ->
                        other != call && line.file.name == target && line.state == STATE_HOLDING
                    }?.key?.let(call::transferToAnother)
                }
            }
        }

    }

    companion object {
        const val FILE = "noir.file"
        const val ECHO_LIMITER = "noir.echoLimiter"
        const val NOISE_SUPPRESSION = "noir.noiseSuppression"
        const val RECORD = "noir.record"
        const val TRANSFER = "noir.transfer"
        const val JOIN = "noir.join"
    }
}

/** Keeps the lines connected that shall receive calls. */
class SipKeeper : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("sip", getString(R.string.sip), NotificationManager.IMPORTANCE_MIN))
        val note = Notification.Builder(this, "sip").setSmallIcon(R.drawable.ic_call).setContentTitle(getString(R.string.sip_running)).setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(10, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(10, note)
        SipEngine.keep = true
        SipEngine.start(this)
        SipEngine.load()
        return START_STICKY
    }

    override fun onDestroy() {
        SipEngine.keep = false
        SipEngine.stopIfIdle()
    }

    companion object {
        /** After every change of the lines, and whenever the phone or the app starts. */
        fun update(context: Context, accounts: List<SipAccount>) {
            val intent = Intent(context, SipKeeper::class.java)
            // Android forbids it at some moments in the background. The next start of the app tries again.
            runCatching { if (accounts.any { it.receive && !it.problem }) context.startForegroundService(intent) else context.stopService(intent) }
        }
    }
}
