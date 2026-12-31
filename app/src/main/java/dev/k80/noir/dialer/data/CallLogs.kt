package dev.k80.noir.dialer.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog
import dev.k80.noir.dialer.agent.Ending
import dev.k80.noir.dialer.rules.Numbers
import kotlin.math.abs

data class LoggedCall(
    val id: Long,
    val number: String,
    val name: String,
    val type: Int,
    val at: Long,
    val seconds: Long,
    val account: String,
    /** The app of the call, or empty for a normal one. */
    val app: String = "",
    /** Non-null when the call agent intercepted/handled this call. */
    val agentEnding: Ending? = null,
    /** Caller ID name or company captured by the agent, if any. */
    val agentName: String = "",
    /** The message of the agent about this call, or 0. */
    val talkId: Long = 0,
)

/** Android's own call log, together with the calls of other apps. */
class CallLogs(private val context: Context) {
    private companion object {
        const val EVERYTHING = 10_000
        const val AGENT_MATCH_WINDOW_MS = 10L * 60 * 1000
    }

    fun all(data: PhoneData, most: Int = 500): List<LoggedCall> {
        val names = HashMap<String, String>()
        fun name(app: String) = names.getOrPut(app) { runCatching { context.packageManager.run { getApplicationLabel(getApplicationInfo(app, 0)).toString() } }.getOrDefault(app) }
        val phone = answered(newest(most), data)
        val others = data.appCalls().map {
            val type = if (!it.incoming) CallLog.Calls.OUTGOING_TYPE else if (it.seconds > 0) CallLog.Calls.INCOMING_TYPE else CallLog.Calls.MISSED_TYPE
            LoggedCall(-it.id, "", it.name.ifEmpty { name(it.app) }, type, it.at, it.seconds, "", name(it.app))
        }
        return (phone + others).sortedByDescending { it.at }.take(most)
    }

    /** Every call with one number, the newest first, however long ago. */
    fun with(number: String, data: PhoneData): List<LoggedCall> =
        if (number.isEmpty()) emptyList() else answered(newest(EVERYTHING).filter { it.number.isNotEmpty() && Numbers.relaxed(it.number, number) }, data)

    /** Adds what the agent made of the calls. */
    private fun answered(calls: List<LoggedCall>, data: PhoneData): List<LoggedCall> {
        val talks = runCatching { data.talkHeads() }.getOrDefault(emptyList())
        return calls.map { call ->
            if (call.number.isEmpty() || talks.isEmpty() || call.type == CallLog.Calls.OUTGOING_TYPE) return@map call
            val matched = talks.filter {
                it.number.isNotEmpty() &&
                    abs(it.at - call.at) <= AGENT_MATCH_WINDOW_MS &&
                    Numbers.relaxed(it.number, call.number)
            }.minByOrNull { abs(it.at - call.at) } ?: return@map call
            val captured = listOf(matched.facts.name, matched.facts.company)
                .filter { it.isNotBlank() }
                .joinToString(", ")
                .ifEmpty { matched.name.takeIf { it.isNotBlank() && !Numbers.relaxed(it, call.number) }.orEmpty() }
            call.copy(agentEnding = matched.ending, agentName = captured, talkId = matched.id)
        }
    }

    fun newest(most: Int = 500): List<LoggedCall> {
        if (context.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return emptyList()
        val rows = arrayOf(
            CallLog.Calls._ID,
            CallLog.Calls.NUMBER,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION,
            CallLog.Calls.PHONE_ACCOUNT_ID,
            CallLog.Calls.NUMBER_PRESENTATION,
            CallLog.Calls.CACHED_MATCHED_NUMBER,
            CallLog.Calls.CACHED_FORMATTED_NUMBER,
        )
        return runCatching {
            context.contentResolver.query(CallLog.Calls.CONTENT_URI.buildUpon().appendQueryParameter(CallLog.Calls.LIMIT_PARAM_KEY, "$most").build(), rows, null, null, "${CallLog.Calls.DATE} DESC")?.use {
                buildList {
                    while (size < most && it.moveToNext()) {
                        val presentation = it.getInt(7)
                        val restricted = presentation == CallLog.Calls.PRESENTATION_RESTRICTED || presentation == CallLog.Calls.PRESENTATION_PAYPHONE
                        val rawNumber = it.getString(1).orEmpty().ifBlank { it.getString(8).orEmpty() }.ifBlank { it.getString(9).orEmpty() }
                        val number = if (restricted) "" else rawNumber
                        val cachedName = it.getString(2).orEmpty().trim()
                        add(LoggedCall(it.getLong(0), number, cachedName, it.getInt(3), it.getLong(4), it.getLong(5), it.getString(6).orEmpty()))
                    }
                }
            }
        }.getOrNull().orEmpty()
    }
}
