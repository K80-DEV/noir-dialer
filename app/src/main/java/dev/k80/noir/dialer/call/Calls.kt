package dev.k80.noir.dialer.call

import android.os.Bundle
import dev.k80.noir.dialer.record.OwnTape
import dev.k80.noir.dialer.record.Taped
import dev.k80.noir.dialer.sip.SipConnections
import android.telecom.Call
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** One call as the call screen shows it. */
data class LiveCall(
    val id: Int, val call: Call, val number: String, val name: String, val state: Int, val incoming: Boolean,
    val emergency: Boolean, val since: Long, val canHold: Boolean, val canMerge: Boolean, val canSwap: Boolean, val conference: Boolean,
    /** What the carrier says about the shown number: true genuine, false faked, null nothing. */
    val genuine: Boolean? = null, val spam: Boolean = false, val silent: Boolean = false,
    /** The file that the line of internet telephony can record into, or null for any other line. */
    val sip: String? = null,
    val micProcessing: MicProcessing? = null,
    val participants: List<Participant> = emptyList(),
    /** The agent is about to answer it, so nothing opens and nothing rings. */
    val forAgent: Boolean = false,
    /** Rings although the phone is on silent, with a sound of its own. */
    val always: Boolean = false,
) {
    val ringing get() = state == Call.STATE_RINGING
    val over get() = state == Call.STATE_DISCONNECTED || state == Call.STATE_DISCONNECTING
    val held get() = state == Call.STATE_HOLDING
    val taped get() = Taped(id, number, name, incoming, emergency, sip?.let { OwnTape(it) { on -> call.sendCallEvent(SipConnections.RECORD, Bundle().apply { putBoolean("on", on) }) } })
}

data class MicProcessing(val echoLimiter: Boolean, val noiseSuppression: Boolean)

data class Participant(val call: Call, val name: String, val canSeparate: Boolean, val canDisconnect: Boolean)

/** The calls that Android has handed to this app. */
object Calls {
    val all = MutableStateFlow<List<LiveCall>>(emptyList())
    val audio = MutableStateFlow(CallRoutes())
    /** Call IDs for which the user temporarily disabled the proximity sensor (non-persistent). */
    val proximityDisabled = MutableStateFlow<Set<Int>>(emptySet())

    fun setProximityDisabled(callId: Int, disabled: Boolean) {
        proximityDisabled.value = if (disabled) proximityDisabled.value + callId else proximityDisabled.value - callId
        service?.refreshProximity()
    }

    fun clearProximityDisabled(callId: Int) {
        if (callId in proximityDisabled.value) {
            proximityDisabled.value = proximityDisabled.value - callId
            service?.refreshProximity()
        }
    }

    /** The call that is on hold with its line open, or 0. To Android it is still an active one. */
    val music = MutableStateFlow(0)
    /** Whether the other person really hears music in it. */
    val musicPlays = MutableStateFlow(false)

    /** Digits that wait for the user's word before they are sent, by call. */
    val rest = MutableStateFlow<Pair<Int, String>?>(null)

    /** Calls that other apps have told Android about. */
    val foreign = java.util.concurrent.atomic.AtomicInteger()

    @Volatile var service: PhoneCallService? = null

    private val quieted = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Android was asked to keep this number silent only because the agent was going to speak first, not because it is suspicious. */
    fun quietForAgent(number: String) { quieted[number] = System.currentTimeMillis() }
    fun wasQuietForAgent(number: String) = quieted.remove(number)?.let { System.currentTimeMillis() - it < 60_000 } == true

    private val ids = java.util.concurrent.atomic.AtomicInteger()

    /** Never used twice, although Android makes a new service for every call. */
    fun newId() = ids.incrementAndGet()

    /** The call the screen is about: one that rings first, then the one being spoken on. */
    fun front(calls: List<LiveCall>): LiveCall? = calls.filter { !it.over }.minByOrNull {
        when (it.state) {
            Call.STATE_RINGING -> 0
            Call.STATE_SELECT_PHONE_ACCOUNT -> 1
            Call.STATE_DIALING, Call.STATE_CONNECTING -> 2
            Call.STATE_ACTIVE -> 3
            else -> 4
        }
    } ?: calls.firstOrNull()

    fun answer(call: LiveCall) = call.call.answer(VideoProfile.STATE_AUDIO_ONLY)
    /** Ends the call that is going on and answers this one. */
    fun endAndAnswer(call: LiveCall) {
        all.value.filter { it.id != call.id && it.state == Call.STATE_ACTIVE }.forEach(::hangUp)
        later.launch {
            withTimeoutOrNull(4_000) { all.first { now -> now.none { it.id != call.id && it.state == Call.STATE_ACTIVE } } }
            all.value.firstOrNull { it.id == call.id && it.ringing }?.let(::answer)
        }
    }
    private val later = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun hangUp(call: LiveCall) = if (call.ringing) call.call.reject(false, null) else call.call.disconnect()
    fun decline(call: LiveCall, text: String) = call.call.reject(true, text)
    fun hold(call: LiveCall) {
        if (call.held) call.call.unhold() else if (service?.holdWithMusic(call) != true) call.call.hold()
    }
    fun merge(call: LiveCall) {
        val candidates = call.call.conferenceableCalls
        if (candidates.size == 1) call.call.conference(candidates.single())
        else if (candidates.isEmpty() && call.call.details.can(Call.Details.CAPABILITY_MERGE_CONFERENCE)) call.call.mergeConference()
    }

    fun tone(call: LiveCall, sign: Char) {
        call.call.playDtmfTone(sign)
    }

    /** Gives the other person to somebody else. Only lines of internet telephony can do that. */
    fun transfer(call: LiveCall, to: String) = call.call.sendCallEvent(SipConnections.TRANSFER, Bundle().apply { putString("to", to) })

    /** Connects the two people one is speaking with, and leaves. */
    fun join(call: LiveCall, other: LiveCall) {
        val target = other.sip?.takeIf { it.isNotEmpty() } ?: return
        call.call.sendCallEvent(SipConnections.JOIN, Bundle().apply { putString(SipConnections.FILE, target) })
    }

    fun micProcessing(call: LiveCall, setting: String, on: Boolean) {
        if (call.sip != null && call.state == Call.STATE_ACTIVE)
            call.call.sendCallEvent(setting, Bundle().apply { putBoolean("on", on) })
    }

    fun toneOff(call: LiveCall) = call.call.stopDtmfTone()
    fun mute(on: Boolean) = service?.setMuted(on)

    fun route(to: CallOutput) = service?.selectOutput(to)

    fun number(details: Call.Details): String =
        if (details.handlePresentation != TelecomManager.PRESENTATION_ALLOWED) "" else details.handle?.schemeSpecificPart.orEmpty()
}
