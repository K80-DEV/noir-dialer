package dev.k80.noir.dialer.link

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.Closeable
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/** Takes 16-bit mono sound and writes it to a file. */
interface SoundFile : Closeable {
    fun write(data: ByteArray, count: Int)
}

/** Uncompressed. The header is right after every write, so a crash loses nothing. */
class WavFile(file: FileDescriptor, private val rate: Int) : SoundFile {
    private val out = FileOutputStream(file).channel.apply { truncate(0); put(header(rate, 0), 0) }
    private var length = 0L

    private fun FileChannel.put(data: ByteBuffer, at: Long) {
        var place = at
        while (data.hasRemaining()) place += write(data, place)
    }

    override fun write(data: ByteArray, count: Int) {
        out.put(ByteBuffer.wrap(data, 0, count), HEADER + length)
        length += count
        out.put(header(rate, length), 0)
    }

    override fun close() = out.close()

    companion object {
        const val HEADER = 44L

        fun header(rate: Int, length: Long): ByteBuffer = ByteBuffer.allocate(HEADER.toInt()).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt((length + 36).toInt()); put("WAVEfmt ".toByteArray()); putInt(16)
            putShort(1); putShort(1); putInt(rate); putInt(rate * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(length.toInt()); flip()
        }
    }
}

/** Compressed as AAC in an M4A file: about 30 MB for an hour at 64 kbit/s. */
class M4aFile(file: FileDescriptor, private val rate: Int, bits: Int) : SoundFile {
    private val muxer = MediaMuxer(file, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
        configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, bits)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        start()
    }
    private var track = -1
    private var bytes = 0L

    private fun time() = bytes * 1_000_000 / (rate * 2L)

    override fun write(data: ByteArray, count: Int) {
        var from = 0
        while (from < count) {
            val index = codec.dequeueInputBuffer(WAIT)
            if (index >= 0) {
                val room = codec.getInputBuffer(index)!!
                val size = minOf(room.capacity(), count - from)
                room.clear()
                room.put(data, from, size)
                codec.queueInputBuffer(index, 0, size, time(), 0)
                from += size
                bytes += size
            }
            drain(false)
        }
    }

    private fun drain(end: Boolean) {
        val info = MediaCodec.BufferInfo()
        val limit = System.nanoTime() + 5_000_000_000
        while (System.nanoTime() < limit) {
            val index = codec.dequeueOutputBuffer(info, if (end) WAIT else 0)
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { track = muxer.addTrack(codec.outputFormat); muxer.start() }
                index >= 0 -> {
                    if (info.size > 0 && track >= 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) muxer.writeSampleData(track, codec.getOutputBuffer(index)!!, info)
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!end) return
            }
        }
    }

    override fun close() {
        try {
            var index = -1
            for (attempt in 1..50) { index = codec.dequeueInputBuffer(WAIT); if (index >= 0) break; drain(false) }
            if (index >= 0) { codec.queueInputBuffer(index, 0, 0, time(), MediaCodec.BUFFER_FLAG_END_OF_STREAM); drain(true) }
        } finally {
            runCatching { codec.stop() }
            codec.release()
            if (track >= 0) runCatching { muxer.stop() }
            muxer.release()
        }
    }

    private companion object {
        const val WAIT = 10_000L
    }
}

/** Makes quiet recordings louder without wrapping around at the loudest parts. */
fun louder(data: ByteArray, count: Int, decibels: Int) {
    if (decibels == 0) return
    val factor = Math.pow(10.0, decibels / 20.0)
    val samples = ByteBuffer.wrap(data, 0, count).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    for (i in 0 until samples.limit()) samples.put(i, (samples[i] * factor).toInt().coerceIn(-32768, 32767).toShort())
}

/** Adds the second sound to the first, without wrapping around where both are loud. */
fun mix(first: ByteArray, second: ByteArray, count: Int) {
    val one = ByteBuffer.wrap(first, 0, count).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    val two = ByteBuffer.wrap(second, 0, count).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    for (i in 0 until one.limit()) one.put(i, (one[i] + two[i]).coerceIn(-32768, 32767).toShort())
}
