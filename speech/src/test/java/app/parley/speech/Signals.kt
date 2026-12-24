package app.parley.speech

import app.parley.speech.audio.ArrayTrack
import app.parley.speech.audio.SAMPLE_RATE
import app.parley.speech.audio.Track
import app.parley.speech.voice.unit
import app.parley.speech.work.Scratch
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/** The same pseudo-random numbers as the Python script that produced the reference values, in -1..1. */
class Noise(private var x: Long) {
    fun next(): Double {
        x = (x * 1103515245 + 12345) % (1L shl 31)
        return x / 1073741824.0 - 1
    }

    fun vector(size: Int = 24) = FloatArray(size) { next().toFloat() }.unit()
}

fun tone(hz: Double, rate: Int, seconds: Double, level: Double = 0.5) =
    FloatArray((rate * seconds).toInt()) { (level * sin(2 * PI * hz * it / rate)).toFloat() }

fun FloatArray.rms(from: Int = 0, to: Int = size): Double {
    var sum = 0.0
    for (i in from until to) sum += this[i] * this[i].toDouble()
    return sqrt(sum / (to - from))
}

internal fun Track.all() = FloatArray(frames).also { read(0, it) }

/** Reads in uneven pieces, to show that where a block starts makes no difference. */
internal fun Track.allInPieces(): FloatArray {
    val out = FloatArray(frames)
    var at = 0
    var size = 37
    while (at < frames) {
        val n = minOf(size, frames - at)
        FloatArray(n).also { read(at, it) }.copyInto(out, at)
        at += n
        size = size * 3 % 5003 + 1
    }
    return out
}

class Stage(val from: Double, val to: Double, val level: Double)

fun bursts(size: Int, vararg stages: Stage) = DoubleArray(size) { i ->
    stages.firstOrNull { i >= (it.from * SAMPLE_RATE).toInt() && i < (it.to * SAMPLE_RATE).toInt() }?.level ?: 0.0
}

/** Twenty seconds of a messenger call: noise bursts for voices, and on the left a 36 ms late echo of the right. */
class MessengerCall {
    val size = 20 * SAMPLE_RATE
    val left: FloatArray
    val right: FloatArray

    init {
        val r = Noise(7)
        val n1 = DoubleArray(size) { r.next() }
        val n2 = DoubleArray(size) { r.next() }
        val n3 = DoubleArray(size) { r.next() }
        val theirs = bursts(size, Stage(1.0, 4.0, .3), Stage(9.0, 12.0, .2), Stage(15.0, 17.0, .3))
        val mine = bursts(size, Stage(5.0, 8.0, .05), Stage(10.0, 11.0, .08), Stage(13.0, 14.5, .03))
        val far = DoubleArray(size) { n1[it] * theirs[it] + n3[it] * .0005 }
        right = FloatArray(size) { far[it].toFloat() }
        left = FloatArray(size) { (n2[it] * mine[it] + (if (it >= 576) far[it - 576] else 0.0) * .1 + n3[it] * .0003).toFloat() }
    }

    internal val leftTrack get() = ArrayTrack(left)
    internal val rightTrack get() = ArrayTrack(right)
}

internal class MemoryScratch : Scratch {
    val parts = mutableMapOf<String, ByteArray>()
    override fun get(name: String) = parts[name]
    override fun put(name: String, bytes: ByteArray) { parts[name] = bytes }
}
