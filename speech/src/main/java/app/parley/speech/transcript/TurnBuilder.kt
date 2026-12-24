package app.parley.speech.transcript

import app.parley.speech.recognition.Word
import app.parley.speech.recognition.joinDigits

/** A stretch of speech by one voice. [first] is the user, or the first of two unnamed voices. */
internal data class VoicedTurn(val startMs: Long, val endMs: Long, val first: Boolean, val text: String)

/** From one mix: [words] in time order, [first] telling whose each word is. */
internal fun turnsFromMix(words: List<Word>, first: (Word) -> Boolean): List<VoicedTurn> {
    val sides = BooleanArray(words.size) { first(words[it]) }
    // A lone word in the middle of the other's flow is a slip of the voice labels. One with a pause next to it is an answer.
    for (i in 1 until words.size - 1) {
        val slip = sides[i] != sides[i - 1] && sides[i] != sides[i + 1] &&
            words[i].start - words[i - 1].end < FLOW && words[i + 1].start - words[i].end < FLOW
        if (slip) sides[i] = sides[i - 1]
    }
    val runs = mutableListOf<Utterance>()
    var from = 0
    for (i in 1..words.size) {
        if (i == words.size || sides[i] != sides[from]) {
            if (i > from) runs += utterances(words.subList(from, i), sides[from], TURN_GAP)
            from = i
        }
    }
    return assemble(runs)
}

/**
 * From separate channels, where both may speak at once. Each side is first cut into utterances, so that words spoken over
 * each other stay in readable sentences instead of alternating word by word.
 */
internal fun turnsFromSides(mine: List<Word>, theirs: List<Word>): List<VoicedTurn> =
    assemble((utterances(mine, true, PAUSE) + utterances(theirs, false, PAUSE)).sortedBy { it.words.first().start })

private class Utterance(val first: Boolean, val words: List<Word>)

private fun utterances(words: List<Word>, first: Boolean, pause: Float): List<Utterance> {
    val joined = joinDigits(words)
    val out = mutableListOf<Utterance>()
    var from = 0
    for (i in 1..joined.size) {
        if (i == joined.size || joined[i].start - joined[i - 1].end >= pause) {
            if (i > from) out += Utterance(first, joined.subList(from, i).toList())
            from = i
        }
    }
    return out
}

private fun assemble(utterances: List<Utterance>): List<VoicedTurn> {
    val turns = mutableListOf<Utterance>()
    for (next in utterances) {
        val last = turns.lastOrNull()
        val gap = if (last == null) 0f else next.words.first().start - last.words.last().end
        if (last != null && last.first == next.first && gap < TURN_GAP) {
            turns[turns.size - 1] = Utterance(last.first, last.words + next.words)
        } else {
            turns += next
        }
    }
    return turns.flatMap { turn -> split(turn.words).map { it.toTurn(turn.first) } }
}

/** A long monologue breaks at the ends of its sentences. */
private fun split(words: List<Word>): List<List<Word>> {
    val out = mutableListOf<List<Word>>()
    var from = 0
    for (i in words.indices) {
        val ended = words[i].text.last() in ".?!" && words[i].end - words[from].start > LONG_TURN
        if (ended || i == words.size - 1) {
            out += words.subList(from, i + 1)
            from = i + 1
        }
    }
    return out
}

private fun List<Word>.toTurn(first: Boolean) = VoicedTurn(
    startMs = (first().start * 1000).toLong(),
    // A word's end is the time its last piece began.
    endMs = (last().end * 1000).toLong() + 200,
    first = first,
    text = joinToString(" ") { it.text },
)

private const val TURN_GAP = 1.5f
private const val PAUSE = .8f
private const val FLOW = .5f
private const val LONG_TURN = 30f
