package dev.k80.noir.dialer.call

import android.provider.CallLog
import android.telecom.Call
import android.telecom.CallScreeningService
import android.telecom.Connection
import android.telephony.TelephonyManager
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.data.CallLogs
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.rules.AnswerRules
import dev.k80.noir.dialer.rules.BlockRules
import dev.k80.noir.dialer.rules.Caller
import dev.k80.noir.dialer.rules.Numbers
import dev.k80.noir.dialer.rules.Past
import dev.k80.noir.dialer.rules.Plan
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
            respondToCall(
                details,
                CallResponse.Builder()
                    .setDisallowCall(refuse)
                    .setRejectCall(refuse)
                    .setSkipNotification(refuse)
                    .setSilenceCall(silent)
                    .build(),
            )
        }
        thread(name = "screening") {
            var suspect = false
            var agentScreen = false
            val reason = runCatching {
                val app = PhoneApp.of(this)
                val number = Calls.number(details)
                val contact = if (number.isEmpty()) false else app.people.has(number)
                val listedSpam = number.isNotEmpty() && app.spam.lists(number)
                val emergency = number.isNotEmpty() && runCatching { getSystemService(TelephonyManager::class.java).isEmergencyNumber(number) }.getOrDefault(false)
                val emergencyCallback = details.hasProperty(Call.Details.PROPERTY_EMERGENCY_CALLBACK_MODE)
                val caller = Caller(
                    number,
                    contact = contact == true,
                    unsure = contact == null,
                    spam = listedSpam,
                    emergency = emergency,
                    emergencyCallback = emergencyCallback,
                )
                // The carrier's own check that the shown number is genuine.
                val forged = android.os.Build.VERSION.SDK_INT >= 30 && details.callerNumberVerificationStatus == Connection.VERIFICATION_STATUS_FAILED
                BlockRules.reason(caller.copy(spam = caller.spam || forged), app.settings.blocking(app.data), LocalDateTime.now()).also { blocked ->
                    val rules = app.settings.suspects()
                    if (blocked == null && (rules.neighbours || rules.waves || rules.twice) && (app.data.allowed() + app.settings.list(Settings.RING_ALWAYS)).none { free -> Numbers.relaxed(free, number) }) {
                        val past = CallLogs(app).newest(300).filter { call -> call.number.isNotEmpty() }.map { call ->
                            // Short talks do not count: that is how long it takes to hang up on a machine.
                            Past(call.number, call.at, call.type == CallLog.Calls.OUTGOING_TYPE || call.seconds >= 30, call.name.isNotEmpty())
                        }
                        suspect = Waves.suspicion(caller, past, rules, System.currentTimeMillis()) != null
                    }
                    // Pre-silence calls that the agent will screen so music/media does not pause before pickup.
                    if (blocked == null && !emergency && !emergencyCallback) {
                        val otherCall = Calls.all.value.any { !it.over }
                        val agentBusy = app.agent.busy()
                        val plan = AnswerRules.plan(
                            known = contact == true,
                            suspect = suspect || listedSpam || forged,
                            emergency = false,
                            otherCall = otherCall,
                            sim = details.accountHandle?.id.orEmpty(),
                            settings = app.settings.answering(),
                            agentBusy = agentBusy,
                            always = AnswerRules.always(number, app.settings.list(Settings.RING_ALWAYS), forged),
                        )
                        agentScreen = plan == Plan.SCREEN
                    }
                }
            }.getOrNull()
            val block = suspect && app().settings.on(Settings.SUSPECTS_BLOCK)
            // Otherwise a call that the agent cannot take after all, such as one of an internet line, would never ring.
            if (agentScreen && !suspect && reason == null) Calls.quietForAgent(Calls.number(details))
            answer(refuse = reason != null || block, silent = (suspect && !block) || agentScreen)
        }
        // Android waits five seconds at most. A slow phone lets the call through.
        android.os.Handler(mainLooper).postDelayed({ answer(false) }, 3_500)
    }
}
