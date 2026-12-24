package app.parley.speech.audio

import kotlin.math.min
import kotlin.math.sqrt

/** Slow automatic gain that lifts a quiet side. Only for separate channels: it did not help a mix. */
internal class LevelledTrack(private val source: Track, alive: Alive) : Track {
    override val frames get() = source.frames
    private val gains: FloatArray

    init {
        val rms = FloatArray(source.frames / WINDOW + 1) { 1e-5f }
        source.forEachBlock(WINDOW, alive) { start, block, count ->
            var sum = 0.0
            for (i in 0 until count) sum += block[i] * block[i].toDouble()
            rms[start / WINDOW] = sqrt(sum / count + 1e-10).toFloat()
        }
        gains = FloatArray(rms.size) { i ->
            val smooth = .25f * rms[maxOf(i - 1, 0)] + .5f * rms[i] + .25f * rms[min(i + 1, rms.size - 1)]
            if (smooth > .003f) (TARGET / smooth).coerceIn(.5f, 8f) else 1f
        }
    }

    override fun read(start: Int, out: FloatArray, count: Int) {
        source.read(start, out, count)
        for (i in 0 until count) {
            val at = ((start + i - WINDOW / 2f) / WINDOW).coerceIn(0f, gains.size - 1f)
            val low = at.toInt()
            val high = min(low + 1, gains.size - 1)
            val gain = gains[low] + (gains[high] - gains[low]) * (at - low)
            out[i] = (out[i] * gain).coerceIn(-1f, 1f)
        }
    }

    private companion object {
        const val WINDOW = 8000
        const val TARGET = .08f
    }
}
