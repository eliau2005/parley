package app.parley.speech.voice

import kotlin.math.abs

internal class OwnerSample(
    val vector: FloatArray,
    /** From separate channels, or from sides the user corrected by hand. */
    val certain: Boolean,
)

internal class OwnerPrint(val vector: FloatArray, val samples: Int)

/**
 * The user's voiceprint from [samples], oldest first. It starts from calls where it is certain
 * whose voice it is, mostly those with separate channels, and then drifts with the mixes in which that voice was recognised.
 */
internal fun ownerPrint(samples: List<OwnerSample>): OwnerPrint? {
    val certain = consistent(samples.filter { it.certain }.map { it.vector })
    if (certain.isEmpty()) return null
    var print = certain.centre()
    var weight = 6f
    var count = certain.size
    for (mix in samples.filterNot { it.certain }) {
        // Checked again each time: it may have been learned under a voiceprint that has since been corrected.
        if ((mix.vector dot print) <= OWNER_SIMILARITY) continue
        print = FloatArray(print.size) { print[it] * weight + mix.vector[it] }.unit()
        weight = minOf(weight + 1, 20f)
        count++
    }
    return OwnerPrint(print, count)
}

internal fun contactPrint(samples: List<FloatArray>): FloatArray? = consistent(samples).takeIf { it.isNotEmpty() }?.centre()

/**
 * Leaves out samples unlike the others: now and then somebody else speaks into the user's phone. With one or two samples
 * there is no telling which is wrong, so both stay.
 */
internal fun consistent(samples: List<FloatArray>): List<FloatArray> = samples.filter { a ->
    val similar = samples.map { (a dot it).toDouble() }.sorted()
    val middle = similar.size / 2
    val median = if (similar.size % 2 == 1) similar[middle] else (similar[middle - 1] + similar[middle]) / 2
    median > MIN_MEDIAN
}

/** Which of two unnamed voices is the user: true for [first], false for [second], null when neither is clear. */
internal fun whichIsOwner(owner: FloatArray, first: FloatArray, second: FloatArray): Boolean? {
    val a = first dot owner
    val b = second dot owner
    return if (maxOf(a, b) < OWNER_SIMILARITY || abs(a - b) < NAMING_MARGIN) null else a > b
}

private const val OWNER_SIMILARITY = .3f
private const val MIN_MEDIAN = .4
private const val NAMING_MARGIN = .15f
