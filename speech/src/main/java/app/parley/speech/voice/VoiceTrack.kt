package app.parley.speech.voice

import app.parley.speech.audio.EchoMask
import app.parley.speech.audio.percentile
import app.parley.speech.audio.toDb
import kotlin.math.abs

/** Which of the two voices speaks when: a list of moments (in seconds, ascending), each belonging to one voice. */
internal class VoiceTrack(private val times: FloatArray, private val first: BooleanArray) {
    val isEmpty get() = times.isEmpty()

    /** Does the first voice (the user, when known) speak at [at]? Decided by the nearest moment. */
    fun isFirst(at: Float): Boolean {
        val i = from(at)
        if (i == times.size) return first[i - 1]
        if (i > 0 && abs(times[i - 1] - at) <= abs(times[i] - at)) return first[i - 1]
        return first[i]
    }

    /** Moments of the first voice minus moments of the second within a stretch. */
    fun evidence(start: Float, end: Float): Int {
        var sum = 0
        var i = from(start)
        while (i < times.size && times[i] < end) sum += if (first[i++]) 1 else -1
        return sum
    }

    /** Index of the first moment at or after [at]. */
    private fun from(at: Float): Int = times.binarySearch(at).let { if (it >= 0) it else -it - 1 }

    companion object {
        val NONE = VoiceTrack(FloatArray(0), BooleanArray(0))

        /** For separate channels: the user where the echo mask is open, else the other party where the right is loud. */
        fun fromChannels(mask: EchoMask, rightEnergy: FloatArray): VoiceTrack {
            if (rightEnergy.isEmpty()) return NONE
            val db = rightEnergy.toDb()
            val floor = maxOf(db.percentile(97.0) - 25, -70f)
            val spoken = db.indices.filter { mask.isMine(it) || db[it] > floor }
            return VoiceTrack(
                FloatArray(spoken.size) { (spoken[it] + .5f) * .02f },
                BooleanArray(spoken.size) { mask.isMine(spoken[it]) },
            )
        }
    }
}
