package dev.k80.noir.dialer.call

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
    private val vibrator = context.getSystemService(Vibrator::class.java)

    @Synchronized
    fun start(accountKey: String? = null) {
        stop()
        val audio = context.getSystemService(AudioManager::class.java)
        if (audio.ringerMode == AudioManager.RINGER_MODE_SILENT) return
        runCatching { vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 1000), 0)) }
        if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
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
            made.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            made.setDataSource(context, ringUri)
            made.isLooping = true
            made.prepare()
            audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }?.let(made::setPreferredDevice)
            made.start()
        }.onFailure { stop() }
    }

    @Synchronized
    fun stop() {
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
        runCatching { vibrator.cancel() }
    }
}
