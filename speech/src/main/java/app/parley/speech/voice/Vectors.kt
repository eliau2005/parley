package app.parley.speech.voice

import kotlin.math.sqrt

internal infix fun FloatArray.dot(other: FloatArray): Float {
    var sum = 0f
    for (i in indices) sum += this[i] * other[i]
    return sum
}

/** Scaled to length 1, so that [dot] is the cosine similarity. */
internal fun FloatArray.unit(): FloatArray {
    val length = sqrt(this dot this) + 1e-9f
    return FloatArray(size) { this[it] / length }
}

/** The direction of this vector plus [weight] times [other]. */
internal fun FloatArray.blend(other: FloatArray, weight: Float) = FloatArray(size) { this[it] + weight * other[it] }.unit()

internal fun List<FloatArray>.centre(): FloatArray {
    val sum = FloatArray(first().size)
    for (v in this) for (i in sum.indices) sum[i] += v[i]
    return sum.unit()
}
