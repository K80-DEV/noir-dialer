package dev.k80.noir.dialer.helper

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * Posts a quiet, deduplicated notification when Shevery/Shizuku stays unreachable
 * past watchdog backoff, with one tap to open the installed manager (or helper).
 * Automatically cleared as soon as the binder recovers.
 */
class HelperRecoveryNotice(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.recovery_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setSound(null, null)
                enableVibration(false)
            },
        )
    }

    fun show() {
        if (!HelperPrefs.recoveryNotices(context)) return
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val launch = launchIntent()
        val open = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val note = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_helper)
            .setContentTitle(context.getString(R.string.recovery_title))
            .setContentText(context.getString(R.string.recovery_text))
            .setStyle(Notification.BigTextStyle().bigText(context.getString(R.string.recovery_text)))
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, note) }
    }

    fun clear() {
        runCatching { manager.cancel(NOTIFICATION_ID) }
    }

    private fun launchIntent(): Intent {
        val pm = context.packageManager
        for (pkg in MANAGERS) {
            pm.getLaunchIntentForPackage(pkg)?.let { return it }
        }
        return Intent(context, HelperActivity::class.java)
    }

    private companion object {
        const val CHANNEL_ID = "helper_recovery"
        const val NOTIFICATION_ID = 4102
        val MANAGERS = listOf("com.hamondev.shevery", "moe.shizuku.privileged.api")
    }
}
