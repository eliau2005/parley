package app.parley.speech.recognition

import app.parley.core.Evidence
import app.parley.speech.audio.Alive
import app.parley.speech.audio.SAMPLE_RATE
import app.parley.speech.audio.Track
import app.parley.speech.audio.percentile
import app.parley.speech.audio.toDb
import app.parley.speech.work.Scratch
import app.parley.speech.work.saved
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** Recognises a short piece of 16 kHz audio at once. Its memory grows steeply with length, so no more than [LONGEST] at a time. */
internal fun interface StretchRecognizer {
    /** Tokens timed from the start of [samples]. */
    fun recognize(samples: FloatArray): List<Token>
}

/** Recognises [track] stretch by stretch. [energy] is that of its frames of [frame] samples; [name] keys the saved stretches. */
internal fun StretchRecognizer.recognize(
    track: Track, energy: FloatArray, frame: Int, name: String, scratch: Scratch, alive: Alive, progress: (Float) -> Unit,
): List<Word> {
    val groups = speechStretches(energy, SAMPLE_RATE / frame).chunked(SAVED_TOGETHER)
    return groups.flatMapIndexed { i, group ->
        scratch.saved("stretches-$name-$i", { Json.encodeToString(WORDS, it).toByteArray() }, { Json.decodeFromString(WORDS, String(it)) }) {
            group.flatMap { range ->
                alive()
                val samples = FloatArray((range.last + 1 - range.first) * frame)
                track.read(range.first * frame, samples)
                val start = (range.first * frame).toFloat() / SAMPLE_RATE
                val end = ((range.last + 1) * frame).toFloat() / SAMPLE_RATE
                // The model hears some silence after the stretch, but its words belong to the stretch.
                joinTokens(recognize(samples)).map { it.copy(start = minOf(it.start + start, end), end = minOf(it.end + start, end)) }
            }
        }.also { progress((i + 1f) / groups.size) }
    }
}

/** Runs of speech between pauses, in frames of [energy]. None is longer than [LONGEST]: longer ones are cut where it is quietest. */
internal fun speechStretches(energy: FloatArray, framesPerSecond: Int): List<IntRange> {
    if (energy.isEmpty()) return emptyList()
    val level = energy.toDb()
    val loud = level.percentile(97.0)
    val background = level.percentile(10.0)
    // One party may be far quieter than the other. Digital silence says nothing about the background, and where nobody ever
    // pauses the quietest moments are speech too.
    val floor = maxOf(loud - 42, if (background > -70) minOf(background + 9, loud - 15) else -99f, -62f)
    val pause = framesPerSecond * 3 / 10
    val runs = mutableListOf<IntRange>()
    for (i in level.indices) {
        if (level[i] <= floor) continue
        val last = runs.lastOrNull()
        if (last != null && i - last.last <= pause) runs[runs.size - 1] = last.first..i else runs += i..i
    }
    val edge = framesPerSecond / 10
    return runs.filter { it.last - it.first + 1 >= framesPerSecond / 5 }
        .flatMap { cut(maxOf(0, it.first - edge)..minOf(energy.size - 1, it.last + edge), energy, framesPerSecond) }
}

private fun cut(run: IntRange, energy: FloatArray, framesPerSecond: Int): List<IntRange> {
    val out = mutableListOf<IntRange>()
    val longest = (LONGEST * framesPerSecond).toInt()
    val window = framesPerSecond / 5
    var start = run.first
    while (run.last + 1 - start > longest) {
        val quietest = (start + 8 * framesPerSecond..start + longest - window).minBy { at ->
            var sum = 0f
            for (i in at until at + window) sum += energy[i]
            sum
        } + window / 2
        out += start until quietest
        start = quietest
    }
    out += start..run.last
    return out
}

/** What one model made of the whole call. [lag]: how much later than spoken its words are timed, in seconds. */
internal class Heard(val words: List<Word>, val evidence: Evidence, val lag: Float)

/**
 * A call in more than one language, heard by a model for each: takes every stretch of speech ([stretches], in seconds) from the
 * model for which most speaks. What a model hears in a language it does not know is worthless, so there is no mixing within one.
 */
internal fun chooseLanguages(heard: List<Heard>, stretches: List<ClosedFloatingPointRange<Float>>): List<Word> {
    if (heard.size < 2 || stretches.isEmpty()) return heard.firstOrNull()?.words.orEmpty()
    val parts = heard.map { model -> model.words.groupBy { word -> nearest(stretches, (word.start + word.end) / 2 - model.lag) } }
    fun wordsIn(stretch: Int, model: Int) = parts[model][stretch].orEmpty()
    fun best(stretch: Int): Int? {
        val seconds = stretches[stretch].run { endInclusive - start }
        return heard.indices.filter { wordsIn(stretch, it).isNotEmpty() }.maxByOrNull { points(wordsIn(stretch, it), heard[it].evidence, seconds) }
    }

    val clear = stretches.indices.map { i -> if (stretches[i].run { endInclusive - start } >= CLEAR) best(i) else null }
    return stretches.indices.flatMap { i ->
        // A second of speech is too little to tell by. It goes with the nearest longer stretch.
        val chosen = clear[i] ?: (maxOf(0, i - 2)..minOf(stretches.size - 1, i + 2)).filter { clear[it] != null }
            .minByOrNull { maxOf(stretches[it].start - stretches[i].endInclusive, stretches[i].start - stretches[it].endInclusive) }
            ?.let { clear[it] }?.takeIf { wordsIn(i, it).isNotEmpty() } ?: best(i)
        chosen?.let { wordsIn(i, it) }.orEmpty()
    }.sortedBy { it.start }
}

private fun nearest(stretches: List<ClosedFloatingPointRange<Float>>, at: Float): Int {
    var i = stretches.binarySearchBy(at) { it.start }
    if (i < 0) i = -i - 2
    if (i < 0) return 0
    return if (i + 1 < stretches.size && stretches[i + 1].start - at < at - stretches[i].endInclusive) i + 1 else i
}

private fun points(words: List<Word>, evidence: Evidence, seconds: Float): Double {
    val text = words.joinToString("") { it.text }
    val letters = text.count(Char::isLetter).coerceAtLeast(1)
    val foreign = text.count { c -> c.isLetter() && evidence.script.none { c in it } }.toDouble() / letters
    val odds = words.flatMap { it.odds }
    val sure = if (odds.isEmpty()) USUAL_ODDS else odds.average().coerceAtLeast(-3.0)
    val plain = words.map { word -> word.text.lowercase().filter(Char::isLetter) }.filter { it.isNotEmpty() }
    val common = if (plain.isEmpty()) 0.0 else plain.count { it in evidence.commonWords }.toDouble() / plain.size
    return evidence.run { bias + this.sure * sure + this.foreign * foreign + this.common * common + rate * text.count(Char::isLetterOrDigit) / seconds }
}

/** In seconds. */
internal const val LONGEST = 15f
private const val CLEAR = 1f
/** For words saved by a version that did not keep how sure the model was. */
private const val USUAL_ODDS = -.6
private const val SAVED_TOGETHER = 16
private val WORDS = ListSerializer(Word.serializer())
