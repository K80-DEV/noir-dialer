package dev.k80.noir.dialer.call

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings as Android
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.data.AppCall
import dev.k80.noir.dialer.data.Settings
import dev.k80.noir.dialer.record.Taped
import dev.k80.noir.dialer.rules.AppCallRules
import kotlin.concurrent.thread

/** Only looks for running calls. Every other notification is passed over without being read. */
class AppCallListener : NotificationListenerService() {
    private class Running(val key: String, val app: String, val name: String, val id: Int, val at: Long)

    private val hand = Handler(Looper.getMainLooper())
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val app by lazy { PhoneApp.of(this) }
    private var running: Running? = null
    private var mode: AudioManager.OnModeChangedListener? = null

    override fun onListenerConnected() {
        if (Build.VERSION.SDK_INT >= 31 && mode == null) mode = AudioManager.OnModeChangedListener { look() }.also { audio.addOnModeChangedListener(mainExecutor, it) }
        look()
    }

    override fun onListenerDisconnected() {
        if (Build.VERSION.SDK_INT >= 31) mode?.let(audio::removeOnModeChangedListener)
        mode = null
        hand.removeCallbacksAndMessages(null)
        stop()
    }

    override fun onNotificationPosted(note: StatusBarNotification?) { if (note != null && note.isOngoing) look() }
    override fun onNotificationRemoved(note: StatusBarNotification?) { if (note != null && note.key == running?.key) look() }

    /** Waits a moment first, because an app that does tell Android about its calls is already looked after. */
    private fun look() {
        hand.removeCallbacksAndMessages(null)
        hand.postDelayed(::check, if (running == null) 2_500 else 500)
    }

    private fun check() {
        val found = if (Calls.foreign.get() > 0) null else runCatching { activeNotifications }.getOrNull().orEmpty().firstOrNull { AppCallRules.runs(seen(it), audio.mode == AudioManager.MODE_IN_COMMUNICATION, packageName) }
        val now = running
        if (now != null) { if (found?.packageName == now.app) return else stop() }
        if (found == null) return
        val made = Running(found.key, found.packageName, found.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().take(100), Calls.newId(), System.currentTimeMillis())
        running = made
        if (app.settings.on(Settings.RECORD_APPS)) app.recorder.start(Taped(made.id, "", made.name, true, false), title(made.app))
    }

    private fun stop() {
        val done = running ?: return
        running = null
        app.recorder.stop(done.id, over = true)
        thread(name = "history") { runCatching { app.data.save(AppCall(0, done.app, done.name, true, done.at, (System.currentTimeMillis() - done.at) / 1000)) } }
    }

    private fun title(app: String) = runCatching { packageManager.run { getApplicationLabel(getApplicationInfo(app, 0)).toString() } }.getOrDefault(app)

    private fun seen(note: StatusBarNotification) = note.notification.let {
        AppCallRules.Seen(note.packageName, it.category.orEmpty(), it.extras.getInt("android.callType"), note.isOngoing, it.flags and Notification.FLAG_FOREGROUND_SERVICE != 0, it.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
    }

    companion object {
        fun allowed(context: Context) = Android.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty().split(':').any { ComponentName.unflattenFromString(it) == ComponentName(context, AppCallListener::class.java) }
    }
}
