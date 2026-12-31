package dev.k80.noir.dialer.update

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobParameters
import android.app.job.JobService
import android.content.Intent
import dev.k80.noir.dialer.MainActivity
import dev.k80.noir.dialer.R
import kotlinx.coroutines.*

class UpdateCheckJob : JobService() {
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (!DialerUpdates.enabled(this)) return false
        work = CoroutineScope(Dispatchers.Main).launch {
            var retry = false
            try {
                val release = withContext(Dispatchers.IO) { DialerUpdates.check(DialerUpdates.includePrereleases(this@UpdateCheckJob)) }
                if (release != null && DialerUpdates.enabled(this@UpdateCheckJob) && release.tag != DialerUpdates.skippedTag(this@UpdateCheckJob)) {
                    notifyUpdate(release.tag)
                } else if (release == null) {
                    withContext(Dispatchers.IO) { DialerUpdates.cleanReady(this@UpdateCheckJob) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Transient network or GitHub failure: ask JobScheduler to back off and retry.
                retry = true
            }
            jobFinished(params, retry)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return false
    }

    override fun onDestroy() {
        work?.cancel()
        super.onDestroy()
    }

    private fun notifyUpdate(tag: String) {
        val prefs = DialerUpdates.preferences(this)
        if (prefs.getString("notified", null) == tag) return
        val notifications = getSystemService(NotificationManager::class.java)
        if (!notifications.areNotificationsEnabled()) return
        val channel = "dialer_updates"
        notifications.createNotificationChannel(NotificationChannel(channel, getString(R.string.dialer_updates), NotificationManager.IMPORTANCE_DEFAULT))
        if (notifications.getNotificationChannel(channel).importance == NotificationManager.IMPORTANCE_NONE) return
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).setAction(MainActivity.UPDATES),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        notifications.notify(527150, Notification.Builder(this, channel).setSmallIcon(R.drawable.ic_call)
            .setContentTitle(getString(R.string.dialer_update_available, tag))
            .setContentText(getString(R.string.dialer_update_review))
            .setContentIntent(open).setAutoCancel(true).build())
        prefs.edit().putString("notified", tag).apply()
    }
}
