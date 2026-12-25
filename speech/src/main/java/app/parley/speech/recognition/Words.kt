package app.parley.speech.recognition

import kotlinx.serialization.Serializable

/** A piece of a word as the model wrote it, with the second at which it was heard and how sure the model was, if it says. */
internal data class Token(val text: String, val at: Float, val logProbability: Float? = null)

/** [start] and [end] are the times of the word's first and last tokens, in seconds; [odds] their log-probabilities. */
@Serializable
internal data class Word(val text: String, val start: Float, val end: Float, val odds: List<Float> = emptyList())

/** Tokens that begin with the word-boundary mark (or a space) start a word; the others continue it. */
internal fun joinTokens(tokens: List<Token>): List<Word> {
    val words = mutableListOf<Word>()
    for (token in tokens) {
        val last = words.lastOrNull()
        if (last == null || token.text.startsWith(WORD_START) || token.text.startsWith(' ')) {
            words += Word(token.text.trimStart(WORD_START, ' '), token.at, token.at, listOfNotNull(token.logProbability))
        } else {
            words[words.size - 1] = last.copy(text = last.text + token.text, end = token.at, odds = last.odds + listOfNotNull(token.logProbability))
        }
    }
    return words.filter { it.text.isNotEmpty() }
}

private const val WORD_START = '\u2581'

/** "4, 1, 3" becomes "413". Two digits alone stay apart: "3, 4 days" is not 34 days. */
internal fun joinDigits(words: List<Word>): List<Word> {
    val out = mutableListOf<Word>()
    var i = 0
    while (i < words.size) {
        var end = i
        while (end < words.size && words[end].isDigit() && (end == i || words[end].start - words[end - 1].end < DIGIT_GAP)) end++
        if (end - i >= 3) {
            val run = words.subList(i, end)
            val tail = run.last().text.drop(1)
            out += Word(run.joinToString("") { it.text.take(1) } + tail, run.first().start, run.last().end)
            i = end
        } else {
            out += words[i++]
        }
    }
    return out
}

private const val DIGIT_GAP = 1.5f

private fun Word.isDigit() = text[0] in '0'..'9' && text.drop(1).all { it in ",.?!" }

/**
 * Removes from [mine] the words that are only an echo of [theirs]: a similar word heard at nearly the same moment.
 * Both lists are in time order.
 */
internal fun dropEchoedWords(mine: List<Word>, theirs: List<Word>): List<Word> {
    var from = 0
    return mine.filterNot { word ->
        while (from < theirs.size && theirs[from].start <= word.start - ECHO_WINDOW) from++
        var i = from
        var echoed = false
        while (!echoed && i < theirs.size && theirs[i].start < word.start + ECHO_WINDOW) {
            echoed = similarity(word.text.bare(), theirs[i].text.bare()) >= ECHO_SIMILARITY
            i++
        }
        echoed
    }
}

private const val ECHO_WINDOW = .7f
private const val ECHO_SIMILARITY = .5

private fun String.bare() = trim(',', '.', '?', '!')

/** Ratcliff-Obershelp: twice the length of the common blocks over the total length. */
internal fun similarity(a: String, b: String): Double =
    if (a.isEmpty() && b.isEmpty()) 1.0 else 2.0 * commonBlocks(a, b) / (a.length + b.length)

private fun commonBlocks(a: String, b: String): Int {
    var best = 0
    var atA = 0
    var atB = 0
    for (i in a.indices) for (j in b.indices) {
        var n = 0
        while (i + n < a.length && j + n < b.length && a[i + n] == b[j + n]) n++
        if (n > best) { best = n; atA = i; atB = j }
    }
    if (best == 0) return 0
    return best + commonBlocks(a.substring(0, atA), b.substring(0, atB)) +
        commonBlocks(a.substring(atA + best), b.substring(atB + best))
}
