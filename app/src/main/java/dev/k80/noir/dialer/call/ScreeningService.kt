package dev.k80.noir.dialer.call

import android.provider.CallLog
import android.telecom.Call
import android.telecom.CallScreeningService
import android.telecom.Connection
import android.telephony.TelephonyManager
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.rules.BlockRules
import dev.k80.noir.dialer.data.CallLogs
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.rules.Caller
import dev.k80.noir.dialer.rules.Numbers
import dev.k80.noir.dialer.rules.Past
import dev.k80.noir.dialer.rules.Waves
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Decides before the phone rings. Whatever goes wrong here, the call must ring. */
class ScreeningService : CallScreeningService() {
    private fun app() = PhoneApp.of(this)

    override fun onScreenCall(details: Call.Details) {
        if (details.callDirection != Call.Details.DIRECTION_INCOMING) return
        val answered = AtomicBoolean()
        fun answer(refuse: Boolean, silent: Boolean = false) {
            if (!answered.compareAndSet(false, true)) return
            respondToCall(details, CallResponse.Builder().setDisallowCall(refuse).setRejectCall(refuse).setSkipNotification(refuse).setSilenceCall(silent).build())
        }
        thread(name = "screening") {
            var suspect = false
            val reason = runCatching {
                val app = PhoneApp.of(this)
                val number = Calls.number(details)
                val caller = Caller(
                    number,
                    contact = number.isNotEmpty() && app.people.name(number) != null,
                    spam = number.isNotEmpty() && app.spam.lists(number),
                    emergency = number.isNotEmpty() && runCatching { getSystemService(TelephonyManager::class.java).isEmergencyNumber(number) }.getOrDefault(false),
                    emergencyCallback = details.hasProperty(Call.Details.PROPERTY_EMERGENCY_CALLBACK_MODE),
                )
                // The carrier's own check that the shown number is genuine.
                val forged = android.os.Build.VERSION.SDK_INT >= 30 && details.callerNumberVerificationStatus == Connection.VERIFICATION_STATUS_FAILED
                BlockRules.reason(caller.copy(spam = caller.spam || forged), app.settings.blocking(app.data), LocalDateTime.now()).also {
                    val rules = app.settings.suspects()
                    if (it != null || !rules.neighbours && !rules.waves && !rules.twice || app.data.allowed().any { free -> Numbers.relaxed(free, number) }) return@also
                    val past = CallLogs(app).newest(300).filter { call -> call.number.isNotEmpty() }.map { call ->
                        // Short talks do not count: that is how long it takes to hang up on a machine.
                        Past(call.number, call.at, call.type == CallLog.Calls.OUTGOING_TYPE || call.seconds >= 30, call.name.isNotEmpty())
                    }
                    suspect = Waves.suspicion(caller, past, rules, System.currentTimeMillis()) != null
                }
            }.getOrNull()
            val block = suspect && app().settings.on(Settings.SUSPECTS_BLOCK)
            answer(reason != null || block, silent = suspect && !block)
        }
        // Android waits five seconds at most. A slow phone lets the call through.
        android.os.Handler(mainLooper).postDelayed({ answer(false) }, 3_500)
    }
}
