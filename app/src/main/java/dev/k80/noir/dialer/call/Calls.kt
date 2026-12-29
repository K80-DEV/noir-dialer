package dev.k80.noir.dialer.call

import android.os.Bundle
import dev.k80.noir.dialer.record.OwnTape
import dev.k80.noir.dialer.record.Taped
import dev.k80.noir.dialer.sip.SipConnections
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import kotlinx.coroutines.flow.MutableStateFlow

/** One call as the call screen shows it. */
data class LiveCall(
    val id: Int, val call: Call, val number: String, val name: String, val state: Int, val incoming: Boolean,
    val emergency: Boolean, val since: Long, val canHold: Boolean, val canMerge: Boolean, val canSwap: Boolean, val conference: Boolean,
    /** What the carrier says about the shown number: true genuine, false faked, null nothing. */
    val genuine: Boolean? = null, val spam: Boolean = false, val silent: Boolean = false,
    /** The file that the line of internet telephony can record into, or null for any other line. */
    val sip: String? = null,
) {
    val ringing get() = state == Call.STATE_RINGING
    val over get() = state == Call.STATE_DISCONNECTED || state == Call.STATE_DISCONNECTING
    val held get() = state == Call.STATE_HOLDING
    val taped get() = Taped(id, number, name, incoming, emergency, sip?.let { OwnTape(it) { on -> call.sendCallEvent(SipConnections.RECORD, Bundle().apply { putBoolean("on", on) }) } })
}

/** The calls that Android has handed to this app. */
object Calls {
    val all = MutableStateFlow<List<LiveCall>>(emptyList())
    val audio = MutableStateFlow<CallAudioState?>(null)

    /** Digits that wait for the user's word before they are sent, by call. */
    val rest = MutableStateFlow<Pair<Int, String>?>(null)

    /** Calls that other apps have told Android about. */
    val foreign = java.util.concurrent.atomic.AtomicInteger()

    @Volatile var service: InCallService? = null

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
    fun hangUp(call: LiveCall) = if (call.ringing) call.call.reject(false, null) else call.call.disconnect()
    fun decline(call: LiveCall, text: String) = call.call.reject(true, text)
    fun hold(call: LiveCall) = if (call.held) call.call.unhold() else call.call.hold()
    fun merge(call: LiveCall) {
        call.call.conferenceableCalls.firstOrNull()?.let(call.call::conference) ?: call.call.mergeConference()
    }

    fun tone(call: LiveCall, sign: Char) {
        call.call.playDtmfTone(sign)
    }

    /** Gives the other person to somebody else. Only lines of internet telephony can do that. */
    fun transfer(call: LiveCall, to: String) = call.call.sendCallEvent(SipConnections.TRANSFER, Bundle().apply { putString("to", to) })

    /** Connects the two people one is speaking with, and leaves. */
    fun join(call: LiveCall) = call.call.sendCallEvent(SipConnections.JOIN, null)

    fun toneOff(call: LiveCall) = call.call.stopDtmfTone()
    fun mute(on: Boolean) = service?.setMuted(on)

    @Suppress("DEPRECATION")
    fun route(to: Int) = service?.setAudioRoute(to)

    fun number(details: Call.Details): String =
        if (details.handlePresentation != TelecomManager.PRESENTATION_ALLOWED) "" else details.handle?.schemeSpecificPart.orEmpty()
}
