package app.parley.speech.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Streaming conversion of one channel to 16 kHz. A windowed-sinc low-pass sits below the new Nyquist frequency, so that
 * nothing above 8 kHz folds back into the speech band. Output is aligned with the input: no delay is added.
 */
internal class Resampler(inputRate: Int, outputRate: Int = SAMPLE_RATE) {
    private val up: Int
    private val down: Int
    private val half: Int
    private val phases: Array<FloatArray>
    private val passThrough = inputRate == outputRate

    private var buffer = FloatArray(0)
    private var held = 0
    /** Input index of buffer[0]. Starts before the first sample, where the signal is silence. */
    private var bufferStart = 0L
    private var received = 0L
    private var produced = 0L

    init {
        val g = gcd(inputRate, outputRate)
        up = outputRate / g
        down = inputRate / g
        val nyquist = min(inputRate, outputRate) / 2.0
        val cutoff = CUTOFF * nyquist / inputRate
        half = ceil(ZERO_CROSSINGS / (2 * nyquist / inputRate)).toInt()
        phases = Array(up) { p -> kernel(p.toDouble() / up, cutoff) }
        held = half
        buffer = FloatArray(half + 4096)
        bufferStart = -half.toLong()
    }

    /** Taps for an output that falls [fraction] of a sample after input sample 0; tap k weighs input k - half + 1. */
    private fun kernel(fraction: Double, cutoff: Double): FloatArray {
        val taps = DoubleArray(2 * half) { k ->
            val t = k - half + 1 - fraction
            val x = 2 * cutoff * t
            val sinc = if (abs(x) < 1e-9) 1.0 else sin(PI * x) / (PI * x)
            val edge = t / half
            if (abs(edge) >= 1) 0.0 else sinc * bessel(BETA * sqrt(1 - edge * edge))
        }
        val sum = taps.sum()
        return FloatArray(taps.size) { (taps[it] / sum).toFloat() }
    }

    /** Room that [process] needs for an input of [count] samples, or [finish] for its rest. */
    fun outputSize(count: Int) = ((held + count + half + 1L) * up / down).toInt() + 2

    /** Converts [count] samples of [input] into [out] and returns how many came out. */
    fun process(input: FloatArray, count: Int, out: FloatArray): Int {
        received += count
        if (passThrough) {
            input.copyInto(out, 0, 0, count)
            return count
        }
        append(input, count)
        return drain(Long.MAX_VALUE, out)
    }

    /** The last samples, whose filter reaches past the end of the input. */
    fun finish(out: FloatArray): Int {
        if (passThrough) return 0
        append(FloatArray(half + 1), half + 1)
        return drain((received * up + down - 1) / down, out)
    }

    /** Takes in [count] samples of silence at no cost. Only for a signal that has been silent from its start. */
    fun skipSilence(count: Int) {
        received += count
        if (passThrough) return
        val end = received
        // The first output whose filter reaches past what has arrived, exactly as [drain] leaves it.
        produced = ((end - half).coerceAtLeast(0) * up + down - 1) / down
        bufferStart = minOf(end, produced * down / up - half + 1)
        held = (end - bufferStart).toInt()
        if (buffer.size < held) buffer = FloatArray(held + 4096)
    }

    private fun append(input: FloatArray, count: Int) {
        if (held + count > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * 2, held + count))
        input.copyInto(buffer, held, 0, count)
        held += count
    }

    private fun drain(limit: Long, out: FloatArray): Int {
        // Everything the loop touches is a local: the compiler cannot keep fields in registers.
        val samples = buffer
        val end = bufferStart + held
        var n = 0
        while (produced < limit) {
            val position = produced * down
            val whole = position / up
            if (whole + half >= end) break
            val centre = (whole - bufferStart).toInt()
            out[n++] = if (up == 1) folded(samples, centre, phases[0], half) else weighted(samples, centre - half + 1, phases[(position % up).toInt()])
            produced++
        }
        val keepFrom = (produced * down / up - half + 1 - bufferStart).coerceIn(0, held.toLong()).toInt()
        samples.copyInto(samples, 0, keepFrom, held)
        held -= keepFrom
        bufferStart += keepFrom
        return n
    }

    private companion object {
        const val ZERO_CROSSINGS = 24.0
        /** Middle of the transition band, as a share of the new Nyquist frequency. */
        const val CUTOFF = 0.94
        const val BETA = 7.0

        /** At a whole ratio, as from 48 kHz, the filter is symmetric: half the multiplications do. */
        fun folded(samples: FloatArray, centre: Int, taps: FloatArray, half: Int): Float {
            var sum = taps[half - 1] * samples[centre]
            var before = centre - 1
            var after = centre + 1
            for (k in half until 2 * half - 1) sum += taps[k] * (samples[before--] + samples[after++])
            return sum
        }

        fun weighted(samples: FloatArray, from: Int, taps: FloatArray): Float {
            var sum = 0f
            for (k in taps.indices) sum += taps[k] * samples[from + k]
            return sum
        }

        fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

        /** Zeroth-order modified Bessel function, which shapes the Kaiser window. */
        fun bessel(x: Double): Double {
            var term = 1.0
            var sum = 1.0
            var k = 1
            while (term > 1e-12 * sum) {
                term *= (x / (2 * k)) * (x / (2 * k))
                sum += term
                k++
            }
            return sum
        }
    }
}
