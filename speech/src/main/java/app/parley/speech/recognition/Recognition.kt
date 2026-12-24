package app.parley.speech.recognition

import app.parley.speech.audio.Alive
import app.parley.speech.audio.SAMPLE_RATE
import app.parley.speech.audio.Track
import app.parley.speech.work.Scratch
import app.parley.speech.work.saved
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

internal interface SpeechRecognizer {
    fun open(): Session

    interface Session : AutoCloseable {
        /** Hands over 16 kHz audio and recognises as much of it as is ready. */
        fun accept(samples: FloatArray)
        /** Marks the end of the audio and returns every token, timed from the start of the session. */
        fun finish(): List<Token>
    }
}

/**
 * Where to cut a long track, in frames of energy. The recogniser compares whole sentences at every step, so its work
 * per second grows with the length of what it has heard; and a finished part need not be repeated if we are stopped.
 * Each cut is at the quietest half second of the last minute of a five-minute part. Shorter tracks stay whole.
 */
internal fun planParts(energy: FloatArray, framesPerSecond: Int): List<IntRange> {
    val longest = 300 * framesPerSecond
    val earliest = 240 * framesPerSecond
    val quiet = framesPerSecond / 2
    val parts = mutableListOf<IntRange>()
    var start = 0
    while (energy.size - start > longest) {
        var sum = 0.0
        for (i in start + earliest until start + earliest + quiet) sum += energy[i]
        var best = sum
        var cut = start + earliest
        for (i in start + earliest + 1..start + longest - quiet) {
            sum += energy[i + quiet - 1] - energy[i - 1]
            if (sum < best) { best = sum; cut = i }
        }
        val end = cut + quiet / 2
        parts += start until end
        start = end
    }
    if (start < energy.size) parts += start until energy.size
    return parts
}

/** Recognises [track] part by part. [energy] is that of its frames of [frame] samples; [name] keys the saved parts. */
internal fun SpeechRecognizer.recognize(
    track: Track, energy: FloatArray, frame: Int, name: String, scratch: Scratch, alive: Alive, progress: (Float) -> Unit,
): List<Word> {
    val words = mutableListOf<Word>()
    for (part in planParts(energy, SAMPLE_RATE / frame)) {
        val from = part.first * frame
        val until = (part.last + 1) * frame
        words += scratch.saved("words-$name-${part.first}", { Json.encodeToString(WORDS, it).toByteArray() }, { Json.decodeFromString(WORDS, String(it)) }) {
            open().use { session ->
                var at = from
                while (at < until) {
                    alive()
                    val block = FloatArray(minOf(BLOCK, until - at))
                    track.read(at, block)
                    session.accept(block)
                    at += block.size
                    progress(at.toFloat() / track.frames)
                }
                // The last word is only written once the model has heard some silence after it.
                session.accept(FloatArray(2 * SAMPLE_RATE))
                val offset = from.toFloat() / SAMPLE_RATE
                joinTokens(session.finish()).map { it.copy(start = it.start + offset, end = it.end + offset) }
            }
        }
        progress(until.toFloat() / track.frames)
    }
    return words
}

/** Small enough that a stop request is noticed within a second or so. */
private const val BLOCK = 5 * SAMPLE_RATE
private val WORDS = ListSerializer(Word.serializer())
