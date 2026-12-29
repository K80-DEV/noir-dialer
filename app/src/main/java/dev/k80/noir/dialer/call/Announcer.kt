package dev.k80.noir.dialer.call

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.data.Settings

/** Says who is calling, with Android's own voice. */
class Announcer(private val context: Context) {
    private var voice: TextToSpeech? = null
    private var said = 0

    @Synchronized
    fun start(name: String) {
        val app = PhoneApp.of(context)
        val mode = app.settings.text(Settings.ANNOUNCE, OFF)
        if (mode == OFF || voice != null) return
        val audio = context.getSystemService(AudioManager::class.java)
        if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        if (mode == HEADPHONES && audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).none { it.type in EARS }) return
        said = 0
        val text = context.getString(R.string.announce_text, name.ifEmpty { context.getString(R.string.hidden_number) })
        voice = TextToSpeech(context.applicationContext) { if (it == TextToSpeech.SUCCESS) speak(text, 1_500) }.apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) = Unit
                override fun onDone(id: String?) { if (id == "name" && ++said < 3) speak(text, 4_000) }
                @Deprecated("Needed by Android")
                override fun onError(id: String?) = Unit
            })
        }
    }

    @Synchronized
    private fun speak(text: String, pause: Long) {
        val now = voice ?: return
        now.playSilentUtterance(pause, TextToSpeech.QUEUE_ADD, "pause")
        now.speak(text, TextToSpeech.QUEUE_ADD, Bundle(), "name")
    }

    @Synchronized
    fun stop() {
        voice?.let { runCatching { it.stop() }; runCatching { it.shutdown() } }
        voice = null
    }

    companion object {
        const val OFF = "off"
        const val HEADPHONES = "headphones"
        const val ALWAYS = "always"
        private val EARS = setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_USB_HEADSET, 26, 23)
    }
}
