package app.parley.speech.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal fun interface AudioDecoder {
    /** Decodes [uri] into [scratch]. The caller closes the result, which deletes the file. */
    fun decode(uri: String, scratch: File, alive: Alive, progress: (Float) -> Unit): CallPcm
}

/** Whatever this phone's codecs can read, OGG Opus first of all, from a content:// or file:// address. */
internal class MediaCodecDecoder(private val context: Context) : AudioDecoder {

    override fun decode(uri: String, scratch: File, alive: Alive, progress: (Float) -> Unit): CallPcm {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, Uri.parse(uri), null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("No audio track")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0
                return Pump(extractor, codec, scratch, durationUs).run(alive, progress)
            } finally {
                codec.release()
            }
        } finally {
            extractor.release()
        }
    }

    private class Pump(
        private val extractor: MediaExtractor, private val codec: MediaCodec,
        private val scratch: File, private val durationUs: Long,
    ) {
        private var writer: CallPcm.Writer? = null
        private var channels = 0
        private var encoding = AudioFormat.ENCODING_PCM_16BIT
        private var blocks = emptyList<FloatArray>()
        private var shorts = ShortArray(0)
        private var floats = FloatArray(0)

        fun run(alive: Alive, progress: (Float) -> Unit): CallPcm {
            try {
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var idleSince = System.nanoTime()
                while (true) {
                    alive()
                    // Every free buffer is filled without waiting: handed one packet at a time, the codec mostly idles.
                    var fed = false
                    while (!inputDone) {
                        val index = codec.dequeueInputBuffer(0)
                        if (index < 0) break
                        inputDone = feed(index)
                        fed = true
                    }
                    val index = codec.dequeueOutputBuffer(info, if (fed) 0 else WAIT_US)
                    if (index >= 0) {
                        idleSince = System.nanoTime()
                        if (info.size > 0) store(codec.getOutputBuffer(index)!!, info)
                        codec.releaseOutputBuffer(index, false)
                        if (durationUs > 0) progress((info.presentationTimeUs.toFloat() / durationUs).coerceIn(0f, 1f))
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    } else if (System.nanoTime() - idleSince > STALLED_NS) {
                        throw IOException("The decoder stalled")
                    }
                }
                return writer?.finish() ?: throw IOException("No audio in the file")
            } catch (e: Throwable) {
                writer?.abandon()
                throw e
            }
        }

        /** Puts the next packet in input buffer [index]. Returns true after the last. */
        private fun feed(index: Int): Boolean {
            val size = extractor.readSampleData(codec.getInputBuffer(index)!!, 0)
            if (size < 0) {
                codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                return true
            }
            codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
            extractor.advance()
            return false
        }

        private fun store(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
            val writer = writer ?: open()
            buffer.position(info.offset).limit(info.offset + info.size)
            buffer.order(ByteOrder.nativeOrder())
            val float = encoding == AudioFormat.ENCODING_PCM_FLOAT
            val count = info.size / (channels * if (float) 4 else 2)
            if (blocks.isEmpty() || blocks[0].size < count) blocks = List(minOf(channels, 2)) { FloatArray(count) }
            // Copied out in one go: reading a direct buffer sample by sample is slow.
            val size = count * channels
            if (float) {
                if (floats.size < size) floats = FloatArray(size)
                buffer.asFloatBuffer().get(floats, 0, size)
            } else {
                if (shorts.size < size) shorts = ShortArray(size)
                buffer.asShortBuffer().get(shorts, 0, size)
            }
            for (c in blocks.indices) {
                val block = blocks[c]
                var at = c
                for (i in 0 until count) {
                    block[i] = if (float) floats[at] else shorts[at] / 32768f
                    at += channels
                }
            }
            writer.write(blocks, count)
        }

        /** The real rate and channel count are known only once the codec has produced something. */
        private fun open(): CallPcm.Writer {
            val format = codec.outputFormat
            channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) encoding = format.getInteger(MediaFormat.KEY_PCM_ENCODING)
            if (encoding != AudioFormat.ENCODING_PCM_16BIT && encoding != AudioFormat.ENCODING_PCM_FLOAT) {
                throw IOException("Unsupported sample format")
            }
            return CallPcm.Writer(scratch, format.getInteger(MediaFormat.KEY_SAMPLE_RATE), minOf(channels, 2)).also { writer = it }
        }
    }

    private companion object {
        const val WAIT_US = 5_000L
        const val STALLED_NS = 15_000_000_000L
    }
}
