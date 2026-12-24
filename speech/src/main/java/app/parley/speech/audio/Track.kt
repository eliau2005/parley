package app.parley.speech.audio

import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sqrt

internal const val SAMPLE_RATE = 16_000

/** Called inside long loops: throws when the work was cancelled. */
internal typealias Alive = () -> Unit

/** One line of 16 kHz audio, read in pieces so that a call of any length fits in memory. */
internal interface Track {
    val frames: Int

    /** Fills [out] from [start]; whatever lies past the end is silence. */
    fun read(start: Int, out: FloatArray, count: Int = out.size)
}

internal class ArrayTrack(private val samples: FloatArray) : Track {
    override val frames get() = samples.size
    override fun read(start: Int, out: FloatArray, count: Int) {
        val n = min(count, frames - start).coerceAtLeast(0)
        if (n > 0) samples.copyInto(out, 0, start, start + n)
        out.fill(0f, n, count)
    }
}

/** Runs over the whole track in blocks. */
internal inline fun Track.forEachBlock(size: Int, alive: Alive, use: (start: Int, block: FloatArray, count: Int) -> Unit) {
    val block = FloatArray(size)
    var start = 0
    while (start < frames) {
        alive()
        val n = min(size, frames - start)
        read(start, block, n)
        use(start, block, n)
        start += n
    }
}

/** Mean square of each whole frame of [frame] samples; a shorter tail is left out. */
internal fun Track.energy(frame: Int, alive: Alive = {}): FloatArray {
    val out = FloatArray(frames / frame)
    forEachBlock(frame * 512, alive) { start, block, count ->
        for (f in 0 until count / frame) {
            var sum = 0.0
            for (i in f * frame until (f + 1) * frame) sum += block[i] * block[i].toDouble()
            out[start / frame + f] = (sum / frame).toFloat()
        }
    }
    return out
}

/** Joins every [n] frames of energy into one longer frame. */
internal fun FloatArray.joinFrames(n: Int) = FloatArray(size / n) { f ->
    var sum = 0f
    for (i in f * n until (f + 1) * n) sum += this[i]
    sum / n
}

internal fun FloatArray.toDb() = FloatArray(size) { (20 * log10(sqrt(this[it].toDouble()) + 1e-6)).toFloat() }

/** Linear interpolation between the two nearest ranks. */
internal fun FloatArray.percentile(p: Double): Float {
    require(isNotEmpty())
    val sorted = sortedArray()
    val rank = p / 100 * (size - 1)
    val low = rank.toInt()
    val high = min(low + 1, size - 1)
    return (sorted[low] + (sorted[high] - sorted[low]) * (rank - low)).toFloat()
}
