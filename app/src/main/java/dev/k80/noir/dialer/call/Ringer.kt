package dev.k80.noir.dialer.call

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.VibrationEffect
import android.os.Vibrator

/** Rings while a call is already open. Android itself would only make a soft tone at the ear then. */
class Ringer(private val context: Context) {
    private var player: MediaPlayer? = null
    private var quietBefore: Int? = null
    private val vibrator = context.getSystemService(Vibrator::class.java)

    private val audio = context.getSystemService(AudioManager::class.java)

    /** On silent, on vibrate, or Do Not Disturb. */
    fun muted() = audio.ringerMode != AudioManager.RINGER_MODE_NORMAL ||
        context.getSystemService(NotificationManager::class.java).currentInterruptionFilter.let { it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN }

    /** With [always] it rings like an alarm clock, which silent mode does not turn off. */
    @Synchronized
    fun start(accountKey: String? = null, always: Boolean = false) {
        stop()
        if (!always && audio.ringerMode == AudioManager.RINGER_MODE_SILENT) return
        val usage = if (always) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_NOTIFICATION_RINGTONE
        val kind = AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        @Suppress("DEPRECATION")
        runCatching { vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 1000), 0), kind) }
        if (!always && audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        if (always) louder()
        val made = MediaPlayer()
        player = made
        val simTone = accountKey?.takeIf { it.isNotBlank() }?.let { key ->
            val raw = dev.k80.noir.dialer.PhoneApp.of(context).settings.text(dev.k80.noir.dialer.data.Settings.SIM_RINGTONE_PREFIX + key)
            raw.takeIf { it.isNotBlank() }?.let { runCatching { android.net.Uri.parse(it) }.getOrNull() }
        }
        val ringUri = simTone
            ?: RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        runCatching {
            made.setAudioAttributes(kind)
            made.setDataSource(context, ringUri)
            made.isLooping = true
            made.prepare()
            audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }?.let(made::setPreferredDevice)
            made.start()
        }.onFailure { stop() }
    }

    /** An alarm that is turned down would not be heard. The volume comes back afterwards. */
    private fun louder() {
        val now = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        val enough = (audio.getStreamMaxVolume(AudioManager.STREAM_ALARM) + 1) / 2
        if (now < enough && runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, enough, 0) }.isSuccess) quietBefore = now
    }

    @Synchronized
    fun stop() {
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
        quietBefore?.let { runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, it, 0) } }
        quietBefore = null
        runCatching { vibrator.cancel() }
    }
}
