package dev.k80.noir.dialer.call

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import dev.k80.noir.dialer.MainActivity
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.data.Reminder
import kotlin.concurrent.thread

/** Reminders to call somebody. They ring like a call, but are none. */
class Reminders(private val context: Context) {
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val data get() = PhoneApp.of(context).data

    fun add(number: String, text: String, at: Long) {
        data.save(Reminder(0, number, text, at))
        plan()
    }

    fun remove(id: Long) {
        context.getSystemService(NotificationManager::class.java).cancel("reminder", id.toInt())
        data.removeReminder(id)
        plan()
    }

    /** One alarm for the next reminder is enough. It plans the one after it. */
    fun plan() {
        val wake = PendingIntent.getBroadcast(context, 0, Intent(context, ReminderReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val next = data.reminders().firstOrNull() ?: return alarms.cancel(wake)
        val at = maxOf(next.at, System.currentTimeMillis() + 500)
        // Without the right to exact alarms, a few minutes late is better than never.
        if (android.os.Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, wake)
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, wake)
    }

    fun ring() {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("reminders", context.getString(R.string.reminders), NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE), AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build())
            enableVibration(true)
        })
        for (item in data.reminders().filter { it.at <= System.currentTimeMillis() + 1_000 }) {
            // Opens the keypad with the number. It never calls by itself.
            val open = PendingIntent.getActivity(context, item.id.toInt(), Intent(context, MainActivity::class.java).setAction(Intent.ACTION_DIAL).setData(Uri.fromParts("tel", item.number, null)), PendingIntent.FLAG_IMMUTABLE)
            manager.notify("reminder", item.id.toInt(), Notification.Builder(context, "reminders").setSmallIcon(R.drawable.ic_call)
                .setContentTitle(PhoneApp.of(context).people.label(item.number) ?: item.number).setContentText(item.text.ifEmpty { context.getString(R.string.reminder_call) })
                .setCategory(Notification.CATEGORY_REMINDER).setContentIntent(open).setAutoCancel(true).setTimeoutAfter(10 * 60_000L).build())
            data.removeReminder(item.id)
        }
        plan()
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val wait = goAsync()
        thread {
            try { if (intent.action == Intent.ACTION_BOOT_COMPLETED) Reminders(context).plan() else Reminders(context).ring() } finally { wait.finish() }
        }
    }
}
