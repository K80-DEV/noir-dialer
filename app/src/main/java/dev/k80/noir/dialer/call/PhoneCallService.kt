package dev.k80.noir.dialer.call

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.telecom.Call
import android.telecom.CallEndpoint
import android.telecom.CallEndpointException
import android.os.OutcomeReceiver
import android.telecom.CallAudioState
import android.telecom.Connection
import android.telecom.InCallService
import android.telephony.TelephonyManager
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.data.AppCall
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.record.Taped
import dev.k80.noir.dialer.rules.AnswerRules
import dev.k80.noir.dialer.rules.Plan
import dev.k80.noir.dialer.rules.RecordRules
import dev.k80.noir.dialer.sip.SipConnections
import dev.k80.noir.dialer.sip.SipLines
import kotlin.concurrent.thread

/** Android connects to this service while there are calls, if NOIR Dialer is the phone app. */
class PhoneCallService : InCallService() {
    private class Entry(val id: Int, val name: String?, val emergency: Boolean, val spam: Boolean, val listener: Call.Callback) { var asked = false; var silent = false; var forAgent = false; var always = false }

    private val ringer by lazy { Ringer(this) }
    private var ringsAlways = false

    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /** Calls of other apps. Those show and ring for themselves, so here they are only written down. */
    private class Foreign(val id: Int, val at: Long, val listener: Call.Callback)
    private val foreign = HashMap<Call, Foreign>()
    private val entries = LinkedHashMap<Call, Entry>()
    private val app by lazy { PhoneApp.of(this) }

    private var endpoints = emptyList<CallEndpoint>()
    private var routeRequest = 0

    override fun onCreate() {
        super.onCreate()
        Calls.service = this
        app.agent.ringLoud = { id -> main.post { ring(id) } }
        app.agent.backToUser = { id -> main.post { Calls.all.value.firstOrNull { it.id == id && it.state == Call.STATE_ACTIVE }?.let(::record) } }
    }

    override fun onCallAdded(call: Call) {
        if (call.details.hasProperty(Call.Details.PROPERTY_SELF_MANAGED)) { return watch(call) }
        val number = Calls.number(call.details)
        val listener = object : Call.Callback() {
            override fun onStateChanged(call: Call, state: Int) = show()
            override fun onDetailsChanged(call: Call, details: Call.Details) = show()
            override fun onConferenceableCallsChanged(call: Call, others: List<Call>) = show()
            override fun onPostDialWait(call: Call, digits: String) { Calls.rest.value = entries[call]?.let { it.id to digits } }
            override fun onParentChanged(call: Call, parent: Call?) = show()
            override fun onChildrenChanged(call: Call, children: List<Call>) = show()
        }
        val emergency = call.details.hasProperty(Call.Details.PROPERTY_EMERGENCY_CALLBACK_MODE) ||
            number.isNotEmpty() && runCatching { getSystemService(TelephonyManager::class.java).isEmergencyNumber(number) }.getOrDefault(false)
        val contactName = app.people.name(number)
        val label = contactName ?: number.takeIf { it.isNotEmpty() }?.let(app.data::tag)
        entries[call] = Entry(Calls.newId(), label, emergency, contactName == null && !emergency && runCatching { app.spam.lists(number) }.getOrDefault(false), listener)
        call.registerCallback(listener)
        // The agent looks for the call here, also if it fails at once.
        Calls.all.value = calls()
        if (state(call) == Call.STATE_RINGING) {
            val entry = entries.getValue(call)
            val suspect = !Calls.wasQuietForAgent(number) && call.details.extras?.getBoolean(Call.EXTRA_SILENT_RINGING_REQUESTED) == true
            val otherCall = entries.size > 1
            val agentBusy = app.agent.busy()
            val forged = Build.VERSION.SDK_INT >= 30 && call.details.callerNumberVerificationStatus == Connection.VERIFICATION_STATUS_FAILED
            val always = AnswerRules.always(number, app.settings.list(Settings.RING_ALWAYS), forged)
            val plan = AnswerRules.plan(
                known = contactName != null,
                suspect = suspect || entry.spam,
                emergency = emergency,
                otherCall = otherCall,
                sim = call.details.accountHandle?.id.orEmpty(),
                settings = app.settings.answering(),
                agentBusy = agentBusy,
                always = always,
            )
            entry.silent = suspect && !always
            entry.always = always && ringer.muted()
            // The agent can only speak into calls of a SIM so far. If busy with another call, it queues silently.
            if (sip(call.details) == null && app.agent.offered(live(call, entry), plan)) {
                entry.silent = true
                entry.forAgent = true
                main.postDelayed({ if (entry.forAgent && entries[call] === entry && state(call) == Call.STATE_RINGING) ring(entry.id) }, AGENT_ANSWERS_MS)
            }
        }
        // Android shows a ringing call through its notification. Everything else opens at once, and before anything that could fail.
        Calls.all.value = calls()
        // Do Not Disturb also keeps notifications from opening.
        if (state(call) != Call.STATE_RINGING || entries[call]?.always == true && entries.size == 1) openScreen()
        show()
    }

    /** The agent cannot take it after all, so now it is a call like any other. */
    private fun ring(id: Int) {
        val entry = entries.values.firstOrNull { it.id == id } ?: return
        entry.silent = false
        // Android opens a new notification by itself, but not always a changed one.
        if (entry.forAgent) app.notifier.gone(id)
        entry.forAgent = false
        show()
    }

    override fun onCallRemoved(call: Call) {
        foreign.remove(call)?.let { Calls.foreign.set(foreign.size); call.unregisterCallback(it.listener); app.recorder.stop(it.id, over = true); return note(call.details, it.at) }
        entries.remove(call)?.let {
            call.unregisterCallback(it.listener)
            app.recorder.stop(it.id, over = true)
            app.agent.gone(it.id)
            if (Calls.rest.value?.first == it.id) Calls.rest.value = null
            Redial(this).ended(call.details, call.details.callDirection == Call.Details.DIRECTION_INCOMING, it.emergency)
            app.notifier.gone(it.id)
            Calls.clearProximityDisabled(it.id)
            if (call.details.callDirection == Call.Details.DIRECTION_INCOMING &&
                call.details.disconnectCause?.code == android.telecom.DisconnectCause.MISSED &&
                !it.silent
            ) {
                val num = Calls.number(call.details)
                app.notifier.missed(num, it.name?.takeIf { n -> n.isNotBlank() } ?: call.details.callerDisplayName.orEmpty().ifBlank { num })
            }
        }
        show()
    }

    @Deprecated("Needed below Android 14")
    override fun onCallAudioStateChanged(state: CallAudioState?) {
        if (Build.VERSION.SDK_INT < 34) {
            Calls.audio.value = CallRoutes.legacy(state)
            ear()
        }
    }

    @androidx.annotation.RequiresApi(34)
    override fun onCallEndpointChanged(callEndpoint: CallEndpoint) {
        Calls.audio.value = Calls.audio.value.copy(current = callEndpoint.toOutput(), changeFailed = false)
        ear()
    }

    @androidx.annotation.RequiresApi(34)
    override fun onAvailableCallEndpointsChanged(availableEndpoints: List<CallEndpoint>) {
        endpoints = availableEndpoints
        Calls.audio.value = Calls.audio.value.copy(available = endpoints.map { it.toOutput() })
    }

    override fun onMuteStateChanged(isMuted: Boolean) {
        Calls.audio.value = Calls.audio.value.copy(muted = isMuted)
    }

    /** False if the call has to be held the usual way. */
    fun holdWithMusic(call: LiveCall) = app.musicHold.toggle(call)

    @Suppress("DEPRECATION")
    fun selectOutput(output: CallOutput) {
        if (Build.VERSION.SDK_INT < 34) {
            output.id.toIntOrNull()?.let(::setAudioRoute)
            return
        }
        val endpoint = endpoints.firstOrNull { it.identifier.toString() == output.id } ?: return
        val request = ++routeRequest
        Calls.audio.value = Calls.audio.value.copy(changeFailed = false)
        requestCallEndpointChange(endpoint, mainExecutor, object : OutcomeReceiver<Void?, CallEndpointException> {
            override fun onResult(result: Void?) = Unit
            override fun onError(error: CallEndpointException) {
                if (Calls.service === this@PhoneCallService && request == routeRequest)
                    Calls.audio.value = Calls.audio.value.copy(changeFailed = true)
            }
        })
    }

    /** The volume or power key while it rings. */
    override fun onSilenceRinger() {
        for (entry in entries.values) entry.silent = true
        show()
    }

    override fun onBringToForeground(showDialpad: Boolean) = openScreen()

    override fun onDestroy() {
        for ((call, entry) in entries) {
            call.unregisterCallback(entry.listener)
            app.recorder.stop(entry.id, over = true)
            app.agent.gone(entry.id)
            app.notifier.gone(entry.id)
            Calls.clearProximityDisabled(entry.id)
        }
        entries.clear()
        for ((call, other) in foreign) { call.unregisterCallback(other.listener); app.recorder.stop(other.id, over = true) }
        foreign.clear()
        Calls.foreign.set(0)
        Calls.all.value = emptyList()
        app.announcer.stop()
        ringer.stop()
        ear()
        if (Calls.service === this) { Calls.service = null; Calls.audio.value = CallRoutes() }
        super.onDestroy()
    }

    private fun watch(call: Call) {
        val id = Calls.newId()
        var asked = false
        fun look(state: Int) {
            if (state != Call.STATE_ACTIVE || asked) return
            asked = true
            if (!app.settings.on(Settings.RECORD_APPS)) return
            val details = call.details
            val number = Calls.number(details)
            val name = details.callerDisplayName?.takeIf { it.isNotBlank() } ?: number
            val title = details.accountHandle?.componentName?.packageName?.let { runCatching { packageManager.run { getApplicationLabel(getApplicationInfo(it, 0)).toString() } }.getOrDefault(it) }.orEmpty()
            app.recorder.start(Taped(id, number, name, details.callDirection == Call.Details.DIRECTION_INCOMING, false), title.ifEmpty { "?" })
        }
        val listener = object : Call.Callback() { override fun onStateChanged(call: Call, state: Int) = look(state) }
        foreign[call] = Foreign(id, System.currentTimeMillis(), listener)
        Calls.foreign.set(foreign.size)
        call.registerCallback(listener)
        look(state(call))
    }

    private fun note(details: Call.Details, at: Long) {
        val app = details.accountHandle?.componentName?.packageName ?: return
        val seconds = if (details.connectTimeMillis > 0) (System.currentTimeMillis() - details.connectTimeMillis) / 1000 else 0
        val name = details.callerDisplayName?.takeIf { it.isNotBlank() } ?: Calls.number(details)
        val data = this.app.data
        thread(name = "history") { runCatching { data.save(AppCall(0, app, name, details.callDirection == Call.Details.DIRECTION_INCOMING, at, seconds)) } }
    }

    private val near by lazy {
        getSystemService(PowerManager::class.java).let { if (it.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) it.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "noir:ear") else null }
    }

    fun refreshProximity() = main.post { ear() }

    /** The screen goes dark at the ear, so that a cheek does not hang up. */
    @Suppress("DEPRECATION")
    @SuppressLint("WakelockTimeout")
    private fun ear() {
        val disabled = Calls.proximityDisabled.value
        val activeCalls = Calls.all.value.filter { !it.ringing && !it.over && !it.held }
        val wanted = Calls.audio.value.current?.type == OutputType.EARPIECE && activeCalls.isNotEmpty() && activeCalls.none { it.id in disabled }
        val lock = near ?: return
        if (wanted && !lock.isHeld) lock.acquire() else if (!wanted && lock.isHeld) lock.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY)
    }

    private fun openScreen() {
        // If Android does not allow it, the notification and the bar in the app still lead to the call.
        runCatching { startActivity(CallActivity.intent(this)) }.onFailure { android.util.Log.w("PhoneCallService", "The screen of the call did not open", it) }
    }

    @Suppress("DEPRECATION")
    private fun state(call: Call) = if (Build.VERSION.SDK_INT >= 31) call.details.state else call.state

    private fun live(call: Call, entry: Entry): LiveCall {
        val details = call.details
        val number = Calls.number(details)
        return LiveCall(
            entry.id, call, number, entry.name ?: details.callerDisplayName?.takeIf { it.isNotBlank() && number.isNotEmpty() } ?: number, state(call),
            details.callDirection == Call.Details.DIRECTION_INCOMING, entry.emergency, details.connectTimeMillis,
            details.can(Call.Details.CAPABILITY_HOLD), call.conferenceableCalls.isNotEmpty() || details.can(Call.Details.CAPABILITY_MERGE_CONFERENCE),
            details.can(Call.Details.CAPABILITY_SWAP_CONFERENCE), details.hasProperty(Call.Details.PROPERTY_CONFERENCE),
            if (Build.VERSION.SDK_INT < 30) null else when (details.callerNumberVerificationStatus) {
                Connection.VERIFICATION_STATUS_PASSED -> true
                Connection.VERIFICATION_STATUS_FAILED -> false
                else -> null
            }, entry.spam, entry.silent, sip(details), details.extras?.takeIf { it.containsKey(SipConnections.ECHO_LIMITER) }?.let {
                MicProcessing(it.getBoolean(SipConnections.ECHO_LIMITER), it.getBoolean(SipConnections.NOISE_SUPPRESSION))
            }, call.children.map { child ->
                val childDetails = child.details
                val visible = Calls.number(childDetails)
                Participant(child, entries[child]?.name ?: visible,
                    childDetails.can(Call.Details.CAPABILITY_SEPARATE_FROM_CONFERENCE),
                    childDetails.can(Call.Details.CAPABILITY_DISCONNECT_FROM_CONFERENCE))
            }, entry.forAgent, entry.always,
        )
    }

    private fun sip(details: Call.Details): String? = if (SipLines.own(this, details.accountHandle)) details.extras?.getString(SipConnections.FILE).orEmpty() else null

    private fun record(call: LiveCall) {
        val known = entries[call.call]?.name != null
        if (RecordRules.records(call.number, known, call.incoming, call.emergency, app.settings.recording())) app.recorder.start(call.taped)
    }

    private fun calls() = entries.filterKeys { it.parent == null }.map { (call, entry) -> live(call, entry) }

    private fun show() {
        val calls = calls()
        Calls.all.value = calls
        ear()
        val rings = calls.firstOrNull { it.ringing && !it.silent }
        if (rings != null && calls.none { it.state == Call.STATE_ACTIVE }) app.announcer.start(rings.name) else app.announcer.stop()
        val always = calls.any { it.ringing && it.always && !it.silent } && calls.none { it.state == Call.STATE_ACTIVE }
        if (always != ringsAlways) { ringsAlways = always; if (always) ringer.start(always = true) else ringer.stop() }
        for (call in calls) {
            if (call.over) {
                app.recorder.stop(call.id, over = true)
                app.notifier.gone(call.id)
                continue
            }
            app.notifier.show(call)
            val entry = entries[call.call] ?: continue
            if (call.state == Call.STATE_ACTIVE && !entry.asked) {
                entry.asked = true
                // The agent keeps its own recording.
                if (!app.agent.handles(call.id)) record(call)
            }
        }
    }

    private companion object {
        /** If the agent has not answered by then, the user has to know of the call. */
        const val AGENT_ANSWERS_MS = 12_000L
    }
}
