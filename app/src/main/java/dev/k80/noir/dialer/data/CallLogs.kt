package dev.k80.noir.dialer.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog

data class LoggedCall(val id: Long, val number: String, val name: String, val type: Int, val at: Long, val seconds: Long, val account: String,
    /** The app of the call, or empty for a normal one. */
    val app: String = "")

/** Android's own call log, together with the calls of other apps. */
class CallLogs(private val context: Context) {
    fun all(data: PhoneData, most: Int = 500): List<LoggedCall> {
        val names = HashMap<String, String>()
        fun name(app: String) = names.getOrPut(app) { runCatching { context.packageManager.run { getApplicationLabel(getApplicationInfo(app, 0)).toString() } }.getOrDefault(app) }
        val others = data.appCalls().map {
            val type = if (!it.incoming) CallLog.Calls.OUTGOING_TYPE else if (it.seconds > 0) CallLog.Calls.INCOMING_TYPE else CallLog.Calls.MISSED_TYPE
            LoggedCall(-it.id, "", it.name.ifEmpty { name(it.app) }, type, it.at, it.seconds, "", name(it.app))
        }
        return (newest(most) + others).sortedByDescending { it.at }.take(most)
    }

    fun newest(most: Int = 500): List<LoggedCall> {
        if (context.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return emptyList()
        val rows = arrayOf(CallLog.Calls._ID, CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION, CallLog.Calls.PHONE_ACCOUNT_ID, CallLog.Calls.NUMBER_PRESENTATION)
        return runCatching {
            context.contentResolver.query(CallLog.Calls.CONTENT_URI.buildUpon().appendQueryParameter(CallLog.Calls.LIMIT_PARAM_KEY, "$most").build(), rows, null, null, "${CallLog.Calls.DATE} DESC")?.use {
                buildList {
                    while (size < most && it.moveToNext()) {
                        val number = if (it.getInt(7) == CallLog.Calls.PRESENTATION_ALLOWED) it.getString(1).orEmpty() else ""
                        add(LoggedCall(it.getLong(0), number, it.getString(2).orEmpty(), it.getInt(3), it.getLong(4), it.getLong(5), it.getString(6).orEmpty()))
                    }
                }
            }
        }.getOrNull().orEmpty()
    }
}
