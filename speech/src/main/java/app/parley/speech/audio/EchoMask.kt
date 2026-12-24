package app.parley.speech.audio

/**
 * On a call with separate channels the microphone also picks up the other party, a few dozen milliseconds late. This finds
 * how loud that echo is and which moments of the left channel are really the user.
 */
internal class EchoMask private constructor(private val mine: BooleanArray) {

    /** Is the user speaking in 20 ms frame [frame]? */
    fun isMine(frame: Int) = frame in mine.indices && mine[frame]

    /** [left] with everything but the user silenced, with 10 ms ramps so that the cuts do not click. */
    fun apply(left: Track): Track = object : Track {
        override val frames get() = left.frames
        private fun open(sample: Int) =
            sample >= 0 && sample / FRAME < mine.size && mine[sample / FRAME]

        override fun read(start: Int, out: FloatArray, count: Int) {
            left.read(start, out, count)
            var sum = 0
            for (i in start - RAMP / 2 until start + RAMP / 2) if (open(i)) sum++
            for (i in 0 until count) {
                val at = start + i
                out[i] = if (at / FRAME < mine.size) out[i] * sum / RAMP else 0f
                if (open(at + RAMP / 2)) sum++
                if (open(at - RAMP / 2)) sum--
            }
        }
    }

    companion object {
        /** 20 ms. */
        const val FRAME = 320
        private const val RAMP = 160
        private const val ECHO_PERCENTILE = 88.0
        private const val MARGIN_DB = 3f
        /** The echo's delay plus a short room tail, in frames. */
        private const val TAIL = 6

        /** From the energy of each 20 ms frame of the two channels. */
        fun find(leftEnergy: FloatArray, rightEnergy: FloatArray): EchoMask {
            val n = minOf(leftEnergy.size, rightEnergy.size)
            if (n == 0) return EchoMask(BooleanArray(0))
            val l = leftEnergy.toDb()
            val now = rightEnergy.toDb()
            val r = FloatArray(n) { i -> (maxOf(0, i - TAIL + 1)..i).maxOf { now[it] } }

            // The floor matters when the other party never spoke: digital silence is not an echo source.
            val loud = maxOf(r.percentile(97.0) - 25, -70f)
            val echo = (0 until n).filter { r[it] > loud }.map { l[it] - r[it] }
            // With almost nothing heard on the right there is no echo to measure, and none to remove.
            val gain = if (echo.size > 50) echo.toFloatArray().percentile(ECHO_PERCENTILE) else -99f
            val floor = l.percentile(97.0) - 30
            val keep = BooleanArray(n) { l[it] > r[it] + gain + MARGIN_DB && l[it] > floor }
            val steady = keep.spread(2, atLeast = 2)
            return EchoMask(steady.spread(7, atLeast = 1))
        }

        /** True where at least [atLeast] frames within [reach] to either side are true. */
        private fun BooleanArray.spread(reach: Int, atLeast: Int): BooleanArray {
            var sum = (0 until minOf(reach, size)).count { this[it] }
            return BooleanArray(size) { i ->
                if (i + reach < size && this[i + reach]) sum++
                if (i - reach - 1 >= 0 && this[i - reach - 1]) sum--
                sum >= atLeast
            }
        }
    }
}
