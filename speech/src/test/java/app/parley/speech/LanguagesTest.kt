package app.parley.speech

import app.parley.core.CallLanguages
import app.parley.core.Evidence
import app.parley.speech.audio.ArrayTrack
import app.parley.speech.audio.energy
import app.parley.speech.recognition.Heard
import app.parley.speech.recognition.LONGEST
import app.parley.speech.recognition.StretchRecognizer
import app.parley.speech.recognition.Token
import app.parley.speech.recognition.Word
import app.parley.speech.recognition.chooseLanguages
import app.parley.speech.recognition.recognize
import app.parley.speech.recognition.speechStretches
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguagesTest {
    /** One word for every 0.4 seconds from [from]. */
    private fun words(from: Int, text: String, odds: Float? = null) =
        text.split(' ').mapIndexed { i, w -> Word(w, from + i * .4f + .3f, from + i * .4f + .4f, if (odds == null) emptyList() else listOf(odds, odds)) }

    private fun heard(language: String, words: List<Word>) =
        Heard(words, CallLanguages.models(setOf(language)).single().evidence, if (language == "he") .2f else 0f)

    private fun choose(hebrew: List<Word>, english: List<Word>, vararg stretches: ClosedFloatingPointRange<Float>) =
        chooseLanguages(listOf(heard("en", english), heard("he", hebrew)), stretches.toList())

    private val hebrew = words(0, "שלום מה שלומך היום אני בסדר גמור", -.4f)
    /** What the English model makes of it. */
    private val garbage = words(0, "Shalom mashlom haym")
    private val english = "so what do you think about it"

    private fun text(words: List<Word>) = words.joinToString(" ") { it.text }

    @Test fun eachStretchKeepsTheModelOfItsLanguage() {
        val chosen = choose(hebrew + words(4, "סווטה יו", -1.8f), garbage + words(4, english), 0f..3f, 4f..7f)
        assertEquals(text(hebrew) + " " + english, text(chosen))
    }

    @Test fun hebrewStaysAsItIsWithoutEnglish() {
        assertEquals(hebrew, choose(hebrew, garbage, 0f..3f))
        assertEquals("the other model heard nothing", hebrew, choose(hebrew, emptyList(), 0f..3f))
        assertEquals("saved before odds were kept", text(hebrew), text(choose(hebrew.map { it.copy(odds = emptyList()) }, garbage, 0f..3f)))
    }

    @Test fun englishStaysAsItIsWithoutHebrew() {
        val said = words(0, english)
        assertEquals(said, choose(words(0, "סווטה יו", -1.8f), said, 0f..3f))
        assertEquals(said, choose(emptyList(), said, 0f..3f))
    }

    @Test fun aMomentGoesWithTheNearestStretch() {
        val moment = Word("Yeah.", 7.6f, 7.8f)
        val also = Word("יא", 7.8f, 7.9f, listOf(-.3f))
        val chosen = choose(hebrew + words(4, "סווטה יו", -1.8f) + also, garbage + words(4, english) + moment, 0f..3f, 4f..7f, 7.5f..8f)
        assertEquals("Yeah.", chosen.last().text)
        assertEquals("alone it stands for itself", listOf("יא"), choose(listOf(also), listOf(moment), 7.5f..8f).map { it.text })
    }

    /** Nothing here knows how many languages there are. */
    @Test fun threeModelsAreToldApartToo() {
        val greek = Evidence(script = listOf('α'..'ω'), foreign = -9.0, bias = -3.0)
        val said = words(8, "καλημερα τι κανεις")
        val chosen = chooseLanguages(
            listOf(
                heard("en", garbage + words(4, english) + words(8, "Kalimera")), heard("he", hebrew + words(4, "סווטה יו", -1.8f)),
                Heard(words(0, "sal ma") + words(4, "so ouat") + said, greek, 0f),
            ),
            listOf(0f..3f, 4f..7f, 8f..10f),
        )
        assertEquals(text(hebrew) + " " + english + " " + text(said), text(chosen))
    }

    @Test fun germanAndHebrewAreToldApart() {
        val german = "ja das ist gut dann sehen wir uns"
        val chosen = chooseLanguages(
            listOf(heard("de", words(0, "Shalom mashlom haym") + words(4, german) + words(8, english)), heard("he", hebrew + words(4, "יא דס איז", -1.8f) + words(8, "סווטה יו", -1.8f))),
            listOf(0f..3f, 4f..7f, 8f..11f),
        )
        assertEquals("its model hears English too", text(hebrew) + " " + german + " " + english, text(chosen))
    }

    private fun tones(seconds: Int, vararg spoken: ClosedFloatingPointRange<Double>, level: Double = .2) = FloatArray(seconds * 16_000).also { out ->
        val tone = tone(400.0, 16_000, seconds.toDouble(), level)
        for (s in spoken) for (i in (s.start * 16_000).toInt() until (s.endInclusive * 16_000).toInt()) out[i] = tone[i]
    }

    private fun stretches(samples: FloatArray) = speechStretches(ArrayTrack(samples).energy(320), 50).map { it.first / 50.0 to (it.last + 1) / 50.0 }

    @Test fun pausesSeparateStretches() {
        // A gap of a fifth of a second is no pause, and a click is no speech.
        val found = stretches(tones(10, 1.0..2.0, 2.2..3.0, 5.0..7.0, 8.0..8.1))
        assertEquals(listOf(.9 to 3.1, 4.9 to 7.1), found)
        assertTrue(stretches(FloatArray(16_000)).isEmpty())
        assertTrue(stretches(FloatArray(0)).isEmpty())
    }

    @Test fun aQuietPartyIsHeardToo() {
        val both = tones(10, 1.0..4.0).also { out -> tones(10, 5.0..8.0, level = .004).forEachIndexed { i, x -> out[i] += x } }
        assertEquals(2, stretches(both).size)
    }

    @Test fun nothingIsLongerThanTheModelMayGet() {
        val found = stretches(tones(60, .5..12.0, 12.1..59.0))
        assertTrue(found.all { it.second - it.first <= LONGEST + .001 })
        assertTrue("no gaps and no overlaps", found.zipWithNext().all { (a, b) -> a.second == b.first })
        assertEquals("cut in the short silence", 12.05, found.first().second, .1)
    }

    @Test fun savedStretchesAreNotHeardAgain() {
        val track = ArrayTrack(tones(8, 1.0..3.0, 5.0..7.0))
        var heard = 0
        val model = StretchRecognizer { samples ->
            heard++
            assertEquals(2.2, samples.size / 16_000.0, .05)
            english.split(' ').mapIndexed { i, w -> Token(" $w", i * .5f) }
        }
        val scratch = MemoryScratch()
        fun run() = model.recognize(track, track.energy(320), 320, "mix", scratch, {}) {}
        val first = run()
        assertEquals("$english $english", text(first))
        assertEquals(4.9f, first[7].start, .03f)
        assertTrue("what was written after the stretch belongs to it", first[6].end <= 3.11f)
        assertEquals(first, run())
        assertEquals(2, heard)
    }
}
