package app.parley.speech

import app.parley.speech.audio.ArrayTrack
import app.parley.speech.recognition.SpeechRecognizer
import app.parley.speech.recognition.Token
import app.parley.speech.recognition.Word
import app.parley.speech.recognition.dropEchoedWords
import app.parley.speech.recognition.joinDigits
import app.parley.speech.recognition.joinTokens
import app.parley.speech.recognition.planParts
import app.parley.speech.recognition.recognize
import app.parley.speech.recognition.similarity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WordsTest {
    private fun words(text: String, start: Float = 0f, step: Float = .4f) =
        text.split(" ").mapIndexed { i, w -> Word(w, start + i * step, start + i * step + .2f) }

    private fun List<Word>.text() = joinToString(" ") { it.text }

    @Test fun tokensBecomeTimedWords() {
        val tokens = listOf(Token("\u2581של", 1f), Token("ום", 1.2f), Token(",", 1.3f), Token(" מה", 2f), Token("\u2581", 2.5f), Token("נשמע", 2.6f))
        assertEquals(listOf(Word("שלום,", 1f, 1.3f), Word("מה", 2f, 2f), Word("נשמע", 2.5f, 2.6f)), joinTokens(tokens))
    }

    @Test fun firstTokenStartsAWordEvenWithoutTheMark() {
        assertEquals("ab", joinTokens(listOf(Token("a", 0f), Token("b", .1f))).text())
    }

    @Test fun spokenDigitsJoin() {
        assertEquals("קוד 413. תודה", joinDigits(words("קוד 4, 1, 3. תודה")).text())
        val joined = joinDigits(words("4, 1, 3"))
        assertEquals(0f, joined.single().start)
        assertEquals(1f, joined.single().end, 1e-5f)
    }

    @Test fun otherNumbersStayApart() {
        assertEquals("עוד 3, 4 ימים", joinDigits(words("עוד 3, 4 ימים")).text())
        assertEquals("12 13 14", joinDigits(words("12 13 14")).text())
        assertEquals("4 1 3", joinDigits(words("4 1 3", step = 3f)).text())
    }

    @Test fun similarityIsThatOfDifflib() {
        assertEquals(0.75, similarity("abcd", "bcde"), 1e-9)
        assertEquals(0.0, similarity("abc", "xyz"), 1e-9)
        assertEquals(0.6153846, similarity("private", "pirate") - 0.1538462, 1e-6)
    }

    @Test fun echoedWordsAreDropped() {
        val theirs = words("שלום מה שלומך היום", start = 10f)
        val mine = listOf(Word("שלומ", 10.05f, 10.2f), Word("בסדר", 10.9f, 11f), Word("היום?", 14f, 14.2f))
        assertEquals("בסדר היום?", dropEchoedWords(mine, theirs).text())
    }

    @Test fun shortTracksStayWhole() {
        assertEquals(listOf(0 until 15_000), planParts(FloatArray(15_000) { 1f }, 50))
        assertTrue(planParts(FloatArray(0), 50).isEmpty())
    }

    @Test fun longTracksAreCutInAPause() {
        val energy = FloatArray(40_000) { 1f }
        for (i in 13_000 until 13_050) energy[i] = 0f
        val parts = planParts(energy, 50)
        assertEquals(0, parts.first().first)
        assertTrue(parts[0].last in 13_005..13_045)
        assertEquals(energy.size - 1, parts.last().last)
        parts.zipWithNext { a, b -> assertEquals(a.last + 1, b.first) }
        assertTrue(parts.all { it.count() <= 15_000 })
    }

    /** Writes one word per opened session, one second in. */
    private class FakeRecognizer : SpeechRecognizer {
        var opened = 0
        val samples = mutableListOf<Int>()
        override fun open() = object : SpeechRecognizer.Session {
            val number = opened++
            var count = 0
            override fun accept(samples: FloatArray) { count += samples.size }
            override fun finish(): List<Token> { samples += count; return listOf(Token("\u2581w$number", 1f)) }
            override fun close() = Unit
        }
    }

    @Test fun partsKeepTheirPlaceAndAreNotRepeated() {
        val frames = 40_000
        val energy = FloatArray(frames) { 1f }
        val track = ArrayTrack(FloatArray(frames * 320))
        val scratch = MemoryScratch()
        val first = FakeRecognizer()
        val words = first.recognize(track, energy, 320, "mix", scratch, {}, {})
        assertEquals(4, first.opened)
        assertEquals(1f, words[0].start)
        assertTrue(words[1].start > 240f)
        assertEquals(frames * 320 + 4 * 32_000, first.samples.sum())

        val second = FakeRecognizer()
        assertEquals(words, second.recognize(track, energy, 320, "mix", scratch, {}, {}))
        assertEquals(0, second.opened)
    }
}
