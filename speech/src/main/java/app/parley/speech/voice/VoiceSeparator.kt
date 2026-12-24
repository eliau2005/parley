package app.parley.speech.voice

/**
 * The voices of a mix. [mine] says for each window whether it is the user or, when not [named], simply one of the two. A
 * centre is null when that voice hardly spoke; both are null when the voices could not be told apart.
 */
internal class SeparatedVoices(
    val mine: BooleanArray, val me: FloatArray?, val other: FloatArray?, val named: Boolean,
    /** Clear enough to learn from. */
    val confident: Boolean,
)

/**
 * Tells the voices of a mix apart. Each window scores its similarity to one voice minus that to the other; both voices
 * are refined from the windows they won. [owner] and [knownContact] are voiceprints learned earlier, when there are any.
 * With [contactIsCertain] the other party's voice is enough to name both.
 */
internal fun separateVoices(
    windows: List<FloatArray>, owner: FloatArray?, knownContact: FloatArray?, contactIsCertain: Boolean = false,
): SeparatedVoices? {
    if (windows.size < MIN_WINDOWS) return null
    // Two voiceprints of one person, one of them learned from the wrong side, would tell nothing apart.
    val contact = knownContact?.takeIf { owner == null || (it dot owner) < SAME_VOICE }
    var other: FloatArray
    var me: FloatArray
    if (owner != null) {
        me = owner
        other = contact ?: windows.nearest(owner, farthest = true)
    } else {
        // Nobody to start from: take the least typical window as one voice and whatever is least like it as the other.
        val average = windows.centre()
        other = contact ?: windows.nearest(windows.minBy { it dot average })
        me = windows.nearest(windows.minBy { it dot other })
    }

    lateinit var labels: BooleanArray
    for (round in 0 until ROUNDS) {
        val next = viterbi(FloatArray(windows.size) { SCALE * ((windows[it] dot me) - (windows[it] dot other)) })
        val settled = round > 0 && next.contentEquals(labels)
        labels = next
        val mine = windows.filterIndexed { i, _ -> next[i] }
        val theirs = windows.filterIndexed { i, _ -> !next[i] }
        if (settled || mine.size < MIN_SIDE || theirs.size < MIN_SIDE) break
        me = owner?.blend(mine.centre(), .8f) ?: mine.centre()
        other = theirs.centre().let { if (contact != null) it.blend(contact, .7f) else it }
    }

    val mine = windows.filterIndexed { i, _ -> labels[i] }
    val theirs = windows.filterIndexed { i, _ -> !labels[i] }
    val named = owner != null || contact != null && contactIsCertain
    // One person split in two gives halves that are nearly the same voice.
    if (mine.size < MIN_SIDE || theirs.size < MIN_SIDE || (mine.centre() dot theirs.centre()) > SAME_VOICE) {
        return oneVoice(windows, owner, contact, named)
    }
    val myCentre = mine.takeIf { it.size >= MIN_LEARN }?.centre()
    val otherCentre = theirs.takeIf { it.size >= MIN_LEARN }?.centre()
    if (!named) {
        if (myCentre == null || otherCentre == null) return oneVoice(windows, null, null, named = false)
        return SeparatedVoices(labels, myCentre, otherCentre, named = false, confident = false)
    }
    // To learn from a call takes more than to name its voices: a mistake here would spread to every other call.
    val confident = owner != null && myCentre != null && otherCentre != null && (myCentre dot otherCentre) < CLEARLY_TWO &&
        mine.map { it dot owner }.average().let { it > LEARN_SIMILARITY && it - theirs.map { v -> v dot owner }.average() > LEARN_MARGIN }
    return SeparatedVoices(labels, myCentre, otherCentre, named = true, confident = confident)
}

/** Everything belongs to one side: a voicemail, or a call in which the other hardly spoke. Nothing is learned from it. */
private fun oneVoice(windows: List<FloatArray>, owner: FloatArray?, contact: FloatArray?, named: Boolean): SeparatedVoices {
    val centre = windows.centre()
    val isOwner = when {
        !named -> true
        owner != null && contact != null -> (centre dot owner) > (centre dot contact)
        owner != null -> (centre dot owner) > ONLY_VOICE
        else -> (centre dot contact!!) <= ONLY_VOICE
    }
    return SeparatedVoices(
        BooleanArray(windows.size) { isOwner }, centre.takeIf { named && isOwner }, centre.takeIf { named && !isOwner }, named, confident = false,
    )
}

private fun List<FloatArray>.nearest(voice: FloatArray, farthest: Boolean = false): FloatArray {
    val ranked = sortedBy { v -> (v dot voice).let { if (farthest) it else -it } }
    return ranked.take(maxOf(3, size / 5)).centre()
}

/** The likeliest sequence of speakers, when changing speaker costs something. [score] is positive for the user. */
internal fun viterbi(score: FloatArray, switchCost: Float = SWITCH_COST): BooleanArray {
    val n = score.size
    val cameFrom = Array(2) { BooleanArray(n) }
    var no = -score[0] / 2
    var yes = score[0] / 2
    for (i in 1 until n) {
        cameFrom[0][i] = yes - switchCost > no
        cameFrom[1][i] = yes > no - switchCost
        val nextNo = maxOf(no, yes - switchCost) - score[i] / 2
        val nextYes = maxOf(yes, no - switchCost) + score[i] / 2
        no = nextNo
        yes = nextYes
    }
    val path = BooleanArray(n)
    path[n - 1] = yes > no
    for (i in n - 1 downTo 1) path[i - 1] = cameFrom[if (path[i]) 1 else 0][i]
    return path
}

private const val MIN_WINDOWS = 6
private const val MIN_SIDE = 3
private const val MIN_LEARN = 5
private const val ROUNDS = 6
private const val SCALE = 12f
private const val SWITCH_COST = .5f
/** Halves of one voice measured 0.82 and up, two different voices 0.77 and down. */
private const val SAME_VOICE = .8f
/** With a single voice in the call: a voice measured 0.84 and up against its own voiceprint, others 0.59 and down. */
private const val ONLY_VOICE = .6f
private const val CLEARLY_TWO = .7f
private const val LEARN_SIMILARITY = .4f
private const val LEARN_MARGIN = .15f
