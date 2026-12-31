package dev.k80.noir.dialer.record

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import dev.k80.noir.dialer.PhoneApp
import dev.k80.noir.dialer.R
import dev.k80.noir.dialer.agent.AgentTape
import dev.k80.noir.dialer.agent.NoirLink
import dev.k80.noir.dialer.agent.SpeechCutter
import dev.k80.noir.dialer.data.Recording
import dev.k80.noir.dialer.data.Settings
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Writes down recordings with the speech recognition that is chosen in NOIR. */
class Transcriber(private val context: Context) {
    private val app get() = PhoneApp.of(context)

    /** Answers what went wrong, or null. */
    suspend fun write(recording: Recording): String? = LOCK.withLock {
        val link = NoirLink(context)
        try {
            val talk = link.connect(8_000) ?: return context.getString(R.string.noir_missing)
            val info = link.info(talk)
            if ("ears" in info.missing) return context.getString(R.string.noir_incomplete, "ears")
            val unknown = info.online - app.settings.list(Settings.AGENT_AGREED).toSet()
            if (unknown.isNotEmpty()) return context.getString(R.string.noir_not_agreed, unknown.joinToString())
            val parts = ArrayList<String>()
            Recordings(context).read(recording) { file -> pieces(file) { sound -> link.hear(talk, sound).trim().takeIf { it.isNotEmpty() }?.let(parts::add) } }
            if (parts.isEmpty()) return context.getString(R.string.agent_no_words)
            // The note may have been changed meanwhile.
            app.data.recordings().firstOrNull { it.id == recording.id }?.let { app.data.save(it.copy(transcript = parts.joinToString("\n"))) }
            null
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (wrong: Exception) {
            wrong.message ?: wrong.javaClass.simpleName
        } finally {
            link.release()
        }
    }

    /** The sentences of a file, a few at once, so that an hour never has to fit into memory. */
    private suspend fun pieces(file: File, use: suspend (ByteArray) -> Unit) {
        val cutter = SpeechCutter()
        var open = ByteArray(0)
        var rest = ByteArray(0)
        decode({ it.setDataSource(file.path) }, context.getString(R.string.cannot_play)) { sound ->
            val all = rest + sound
            var at = 0
            while (at + SpeechCutter.PART <= all.size) {
                cutter.add(all.copyOfRange(at, at + SpeechCutter.PART))?.let { open += it }
                at += SpeechCutter.PART
                if (open.size > 20 * SpeechCutter.RATE * 2) { val ready = open; open = ByteArray(0); use(ready) }
            }
            rest = all.copyOfRange(at, all.size)
        }
        // The last sentence may end with the file instead of a pause.
        repeat(50) { cutter.add(ByteArray(SpeechCutter.PART))?.let { open += it } }
        if (open.isNotEmpty()) use(open)
    }

    companion object {
        private val LOCK = Mutex()

        /** Any sound that Android can read, as 16-bit mono of [SpeechCutter.RATE] Hz, piece by piece. */
        suspend fun decode(open: (MediaExtractor) -> Unit, unreadable: String, use: suspend (ByteArray) -> Unit) {
            val source = MediaExtractor()
            var codec: MediaCodec? = null
            try {
                open(source)
                val track = (0 until source.trackCount).firstOrNull { source.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") } ?: throw IOException(unreadable)
                source.selectTrack(track)
                val format = source.getTrackFormat(track)
                val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).also { codec = it }
                decoder.configure(format, null, null, 0)
                decoder.start()
                val info = MediaCodec.BufferInfo()
                var over = false
                while (true) {
                    if (!over) decoder.dequeueInputBuffer(10_000).takeIf { it >= 0 }?.let { index ->
                        val count = source.readSampleData(decoder.getInputBuffer(index)!!, 0)
                        if (count < 0) { over = true; decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM) }
                        else { decoder.queueInputBuffer(index, 0, count, source.sampleTime, 0); source.advance() }
                    }
                    val index = decoder.dequeueOutputBuffer(info, 10_000)
                    if (index < 0) continue
                    val data = decoder.getOutputBuffer(index)!!.apply { position(info.offset); limit(info.offset + info.size) }
                    val now = decoder.outputFormat
                    val sound = mono(data, now.getInteger(MediaFormat.KEY_CHANNEL_COUNT), now.containsKey(MediaFormat.KEY_PCM_ENCODING) && now.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT)
                    decoder.releaseOutputBuffer(index, false)
                    if (sound.isNotEmpty()) use(AgentTape.convert(sound, now.getInteger(MediaFormat.KEY_SAMPLE_RATE)))
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            } finally {
                codec?.let { runCatching { it.stop() }; it.release() }
                source.release()
            }
        }

        fun mono(data: ByteBuffer, channels: Int, float: Boolean): ByteArray {
            data.order(ByteOrder.nativeOrder())
            val frames = data.remaining() / (if (float) 4 else 2) / channels.coerceAtLeast(1)
            val made = ByteBuffer.allocate(frames * 2).order(ByteOrder.LITTLE_ENDIAN)
            repeat(frames) {
                var sum = 0f
                repeat(channels) { sum += if (float) data.getFloat() * 32767 else data.getShort().toFloat() }
                made.putShort((sum / channels).toInt().coerceIn(-32768, 32767).toShort())
            }
            return made.array()
        }
    }
}
