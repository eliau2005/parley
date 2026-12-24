package app.parley.speech.audio

import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal enum class Layout {
    /** Both sides of the call in one mix, copied to both channels (or a single channel). */
    MIX,
    /** Right: only the other party. Left: the user's microphone, with an echo of the right. */
    SEPARATE,
}

/** How alike the two channels are, gathered while the audio streams by. */
internal class ChannelComparison {
    private var n = 0L
    private var sumL = 0.0
    private var sumR = 0.0
    private var sumLL = 0.0
    private var sumRR = 0.0
    private var sumLR = 0.0

    /** [middle] of the two channels, and half their difference, which is left out while they are the same. */
    fun add(middle: FloatArray, side: FloatArray?, count: Int) {
        var l = 0.0
        var r = 0.0
        var ll = 0.0
        var rr = 0.0
        var lr = 0.0
        for (i in 0 until count) {
            val half = if (side == null) 0f else side[i]
            val a = (middle[i] + half).toDouble()
            val b = (middle[i] - half).toDouble()
            l += a; r += b; ll += a * a; rr += b * b; lr += a * b
        }
        sumL += l; sumR += r; sumLL += ll; sumRR += rr; sumLR += lr
        n += count
    }

    fun layout(): Layout {
        if (n == 0L) return Layout.MIX
        val varL = sumLL / n - (sumL / n) * (sumL / n)
        val varR = sumRR / n - (sumR / n) * (sumR / n)
        val silentL = varL < SILENCE
        val silentR = varR < SILENCE
        if (silentL && silentR) return Layout.MIX
        // One side never spoke: a mix would have reached both channels.
        if (silentL || silentR) return Layout.SEPARATE
        val correlation = (sumLR / n - (sumL / n) * (sumR / n)) / sqrt(varL * varR)
        return if (correlation < SAME_MIX) Layout.SEPARATE else Layout.MIX
    }

    private companion object {
        /** Regular calls measure about 1.0 and messenger calls -0.24 to 0.04. */
        const val SAME_MIX = 0.9
        /** Variance of about -80 dBFS: digital silence plus codec noise. */
        const val SILENCE = 1e-8
    }
}

/**
 * The decoded call at 16 kHz, kept in scratch files as 16-bit samples: an hour of two channels as floats would not fit in
 * an app's memory. One file holds the middle of the two channels and the other, only where they differ, half their
 * difference; most calls are one mix on both channels, and then the second costs nothing. [close] deletes the files.
 */
internal class CallPcm private constructor(middle: File, side: File?, val frames: Int, val layout: Layout) : Closeable {
    private val middleFile = SampleFile(middle)
    private val sideFile = side?.let(::SampleFile)

    val mix: Track = combined(0)
    val left: Track = if (sideFile == null) mix else combined(1)
    val right: Track = if (sideFile == null) mix else combined(-1)

    val durationMs: Long get() = frames * 1000L / SAMPLE_RATE

    /** The middle plus [sign] times the side. */
    private fun combined(sign: Int) = object : Track {
        override val frames get() = this@CallPcm.frames
        override fun read(start: Int, out: FloatArray, count: Int) {
            val n = min(count, frames - start).coerceAtLeast(0)
            if (n > 0) {
                middleFile.read(start, out, n, 0)
                if (sign != 0) sideFile?.read(start, out, n, sign)
            }
            out.fill(0f, n, count)
        }
    }

    override fun close() {
        middleFile.close()
        sideFile?.close()
    }

    private class SampleFile(private val file: File) : Closeable {
        private val input = RandomAccessFile(file, "r")
        private var bytes = ByteArray(0)

        /** Puts the samples in [out], or adds them [sign] times when that is not 0. */
        fun read(start: Int, out: FloatArray, count: Int, sign: Int) {
            val size = count * 2
            if (bytes.size < size) bytes = ByteArray(size)
            val b = bytes
            input.seek(start * 2L)
            input.readFully(b, 0, size)
            for (i in 0 until count) {
                val sample = ((b[2 * i].toInt() and 0xff) or (b[2 * i + 1].toInt() shl 8)) / 32768f
                out[i] = if (sign == 0) sample else out[i] + sign * sample
            }
        }

        override fun close() {
            input.close()
            file.delete()
        }
    }

    /** Resamples what the decoder gives and writes it down. [abandon] or [finish] must follow. */
    class Writer(private val file: File, inputRate: Int, private val channels: Int) {
        private val sideFile = File(file.path + ".side")
        private val middle = Line(file, inputRate)
        private val side = if (channels == 2) Line(sideFile, inputRate) else null
        private val comparison = ChannelComparison()
        private var different = false
        /** Energy of the last second or so, of the middle and of the side. */
        private var loudness = 0.0
        private var difference = 0.0
        private var frames = 0
        private var m = FloatArray(0)
        private var s = FloatArray(0)

        init { require(channels in 1..2) }

        /** [blocks] has one array per channel, of which the first [count] samples count. */
        fun write(blocks: List<FloatArray>, count: Int) {
            if (side == null) {
                frames += middle.write(blocks[0], count)
                return
            }
            split(blocks[0], blocks[1], count)
            val n = middle.write(m, count)
            // Once the channels have differed, everything counts: from then on they are two sides.
            if (!different) different = difference > QUIET && difference > SAME * loudness
            if (different) {
                side.write(s, count)
                comparison.add(middle.out, side.out, n)
            } else {
                side.skip(count, n)
                comparison.add(middle.out, null, n)
            }
            frames += n
        }

        private fun split(left: FloatArray, right: FloatArray, count: Int) {
            if (m.size < count) { m = FloatArray(count); s = FloatArray(count) }
            val mid = m
            val half = s
            var midSum = 0f
            var halfSum = 0f
            for (i in 0 until count) {
                val a = (left[i] + right[i]) * .5f
                val b = (left[i] - right[i]) * .5f
                mid[i] = a
                half[i] = b
                midSum += a * a
                halfSum += b * b
            }
            loudness = FADE * loudness + (1 - FADE) * midSum / count
            difference = FADE * difference + (1 - FADE) * halfSum / count
        }

        fun finish(): CallPcm {
            val n = middle.finish()
            if (different) {
                side!!.finish()
                comparison.add(middle.out, side.out, n)
            }
            side?.close()
            frames += n
            if (!different) sideFile.delete()
            return CallPcm(file, sideFile.takeIf { different }, frames, if (different) comparison.layout() else Layout.MIX)
        }

        fun abandon() {
            runCatching { middle.close() }
            runCatching { side?.close() }
            file.delete()
            sideFile.delete()
        }

        private companion object {
            const val FADE = .98
            /** Mean square of about -55 dBFS: below it only codec noise tells the channels apart. */
            const val QUIET = 3e-6
            /** A side 20 dB under the middle means a correlation of about 0.98, far above any call with two sides. */
            const val SAME = .01
        }
    }

    /** One resampled line on its way to its file. */
    private class Line(file: File, inputRate: Int) : Closeable {
        private val stream = BufferedOutputStream(file.outputStream(), 1 shl 16)
        private val resampler = Resampler(inputRate)
        private var bytes = ByteArray(0)
        /** Samples of silence not written yet, and never written if nothing follows. */
        private var skipped = 0
        var out = FloatArray(0)
            private set

        fun write(input: FloatArray, count: Int): Int {
            reserve(count)
            return store(resampler.process(input, count, out))
        }

        /** Silence from the start of the call until now, [produced] samples of it at the new rate. */
        fun skip(count: Int, produced: Int) {
            resampler.skipSilence(count)
            skipped += produced
        }

        fun finish(): Int {
            reserve(0)
            return store(resampler.finish(out)).also { close() }
        }

        private fun reserve(count: Int) {
            val size = maxOf(resampler.outputSize(count), count)
            if (out.size < size) out = FloatArray(size)
        }

        private fun store(n: Int): Int {
            if (bytes.size < n * 2) bytes = ByteArray(n * 2)
            while (skipped > 0) {
                val zeros = min(skipped, ZEROS.size / 2)
                stream.write(ZEROS, 0, zeros * 2)
                skipped -= zeros
            }
            val from = out
            val to = bytes
            for (i in 0 until n) {
                val sample = (from[i] * 32768f).roundToInt().coerceIn(-32768, 32767)
                to[2 * i] = sample.toByte()
                to[2 * i + 1] = (sample shr 8).toByte()
            }
            stream.write(to, 0, n * 2)
            return n
        }

        override fun close() = stream.close()

        private companion object { val ZEROS = ByteArray(1 shl 16) }
    }
}
