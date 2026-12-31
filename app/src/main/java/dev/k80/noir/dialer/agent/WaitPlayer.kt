package dev.k80.noir.dialer.agent

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack

/** Lets the user hear what callers would hear. */
object WaitPlayer {
    fun play(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        runCatching {
            val track = AudioTrack.Builder().setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(bytes.size)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(WaitSound.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()).build()
            try {
                track.write(bytes, 0, bytes.size)
                track.play()
                Thread.sleep(bytes.size * 1000L / (WaitSound.RATE * 2) + 200)
            } finally { track.release() }
        }
    }
}
