package dev.k80.noir.dialer.call

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telecom.Call
import android.telecom.DisconnectCause
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.rules.RedialRules

/** Calls a busy number again after a while. The user sees it and can stop it at any time. */
class Redial(private val context: Context) {
    private val settings get() = PhoneApp.of(context).settings
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val notes = context.getSystemService(NotificationManager::class.java)

    fun ended(details: Call.Details, incoming: Boolean, emergency: Boolean) {
        val number = Calls.number(details)
        val tries = if (settings.text(NUMBER) == number) settings.text(TRIES).toIntOrNull() ?: 0 else 0
        val most = settings.text(Settings.REDIAL, "0").toIntOrNull() ?: 0
        if (!RedialRules.again(details.disconnectCause?.code == DisconnectCause.BUSY, incoming, emergency, number, tries, most)) {
            if (settings.text(NUMBER) == number) stop()
            return
        }
        settings.set(NUMBER, number)
        settings.set(TRIES, "${tries + 1}")
        val wait = (settings.text(Settings.REDIAL_SECONDS, "30").toLongOrNull() ?: 30).coerceIn(5, 600) * 1000
        val at = System.currentTimeMillis() + wait
        if (android.os.Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, act(CALL)) else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, act(CALL))
        notes.notify("redial", 0, Notification.Builder(context, "ongoing").setSmallIcon(R.drawable.ic_call).setContentTitle(context.getString(R.string.redial_busy, PhoneApp.of(context).people.label(number) ?: number))
            .setContentText(context.getString(R.string.redial_again, tries + 1, most)).setOngoing(true).setWhen(at).setUsesChronometer(true).setChronometerCountDown(true).setShowWhen(true)
            .addAction(Notification.Action.Builder(null, context.getString(R.string.cancel), act(STOP)).build()).build())
    }

    fun call() {
        notes.cancel("redial", 0)
        val number = settings.text(NUMBER)
        // Whoever is on the phone by now must not be disturbed.
        if (number.isEmpty() || Calls.all.value.any { !it.over } || !Dialer(context).call(number)) stop()
    }

    fun stop() {
        alarms.cancel(act(CALL))
        notes.cancel("redial", 0)
        settings.set(NUMBER, "")
        settings.set(TRIES, "0")
    }

    private fun act(what: String) = PendingIntent.getBroadcast(context, 0, Intent(context, RedialReceiver::class.java).setAction(what), PendingIntent.FLAG_IMMUTABLE)

    companion object {
        const val CALL = "redial"
        const val STOP = "stop"
        private const val NUMBER = "redial_number"
        private const val TRIES = "redial_tries"
    }
}

class RedialReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Redial.CALL) Redial(context).call() else Redial(context).stop()
    }
}
