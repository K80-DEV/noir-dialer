package dev.k80.noir.dialer.helper

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.view.accessibility.AccessibilityEvent

/**
 * The second way to record, for when Shizuku or Shevery is not running, for example after a restart.
 * Android lets an accessibility service hear along during calls. It asks for no events and cannot read the screen.
 */
class BackupEar : AccessibilityService() {
    override fun onServiceConnected() { active = true }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onDestroy() {
        active = false
        super.onDestroy()
    }

    companion object {
        @Volatile var active = false
            private set

        fun allowed(context: Context) = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        fun ready(context: Context) = active && allowed(context)

        @SuppressLint("MissingPermission")
        fun open(rate: Int): AudioRecord {
            val smallest = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val made = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(smallest * 4, rate))
            try {
                check(made.state == AudioRecord.STATE_INITIALIZED) { "This phone refuses the microphone during calls." }
                made.startRecording()
                check(made.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "This phone refuses the microphone during calls." }
            } catch (wrong: IllegalStateException) {
                made.release()
                throw wrong
            }
            return made
        }
    }
}
