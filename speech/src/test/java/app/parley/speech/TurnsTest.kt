package app.parley.speech

import app.parley.speech.recognition.Word
import app.parley.speech.transcript.VoicedTurn
import app.parley.speech.transcript.turnsFromMix
import app.parley.speech.transcript.turnsFromSides
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnsTest {
    private fun words(text: String, start: Float, step: Float = .4f) =
        text.split(" ").mapIndexed { i, w -> Word(w, start + i * step, start + i * step + .2f) }

    private fun List<VoicedTurn>.script() = map { (if (it.first) "A: " else "B: ") + it.text }

    @Test fun speakersAlternate() {
        val words = words("שלום, מה נשמע?", 0f) + words("הכול טוב.", 2f) + words("יופי.", 3.5f)
        val turns = turnsFromMix(words) { it.start < 1.9f || it.start > 3f }
        assertEquals(listOf("A: שלום, מה נשמע?", "B: הכול טוב.", "A: יופי."), turns.script())
        assertEquals(0L, turns[0].startMs)
        assertEquals(1200L, turns[0].endMs)
    }

    @Test fun loneWordInsideAFlowIsNotATurn() {
        val words = words("a b c d e", 0f)
        assertEquals(listOf("A: a b c d e"), turnsFromMix(words) { it.text != "c" }.script())
    }

    @Test fun shortAnswerAfterAPauseIsATurn() {
        val words = words("a b", 0f) + words("כן", 1.5f) + words("c d", 2.6f)
        assertEquals(listOf("A: a b", "B: כן", "A: c d"), turnsFromMix(words) { it.text != "כן" }.script())
    }

    @Test fun longPauseStartsANewTurn() {
        assertEquals(listOf("A: a b", "A: c d"), turnsFromMix(words("a b", 0f) + words("c d", 3f)) { true }.script())
    }

    @Test fun talkingOverEachOtherStaysReadable() {
        val mine = words("a b c d e f g h", 0f)
        val theirs = words("one two three", 1.1f)
        assertEquals(listOf("A: a b c d e f g h", "B: one two three"), turnsFromSides(mine, theirs).script())
    }

    @Test fun sidesInterleaveAtPauses() {
        val mine = words("a b", 0f) + words("c d", 3f)
        val theirs = words("one two", 1.4f)
        assertEquals(listOf("A: a b", "B: one two", "A: c d"), turnsFromSides(mine, theirs).script())
    }

    @Test fun monologueBreaksAtSentenceEnds() {
        val words = List(200) { Word(if (it % 10 == 9) "end." else "w", it * .4f, it * .4f + .2f) }
        val turns = turnsFromMix(words) { true }
        assertTrue(turns.size in 2..3)
        assertTrue(turns.all { it.text.endsWith("end.") })
        assertEquals(200, turns.sumOf { it.text.split(" ").size })
    }

    @Test fun phoneNumberIsJoinedAcrossGroups() {
        val digits = words("0, 5, 4,", 0f) + words("1, 2, 3.", 2f)
        assertEquals(listOf("B: 054123."), turnsFromSides(emptyList(), digits).script())
    }

    @Test fun nothingSaidIsNoTurns() {
        assertTrue(turnsFromMix(emptyList()) { true }.isEmpty())
        assertTrue(turnsFromSides(emptyList(), emptyList()).isEmpty())
    }
}
