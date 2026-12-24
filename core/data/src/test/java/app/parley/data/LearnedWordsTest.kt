package app.parley.data

import app.parley.core.CallApp
import app.parley.core.Direction
import app.parley.core.Occurrences
import app.parley.core.WordChange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LearnedWordsTest {
    private val library = Library(Dispatchers.IO)
    private val transcripts = library.transcripts
    private val words = library.words
    private val gmal = WordChange("גמל", "גב״ל")

    @After fun close() = library.db.close()

    private suspend fun add(vararg ids: String) = ids.forEach { id ->
        library.db.recordings().insert(
            RecordingEntity(
                id = id, startedAt = 0, direction = Direction.INCOMING, app = CallApp.PHONE, contactName = null, number = null,
                partyKey = null, durationMs = 1, sizeBytes = 1, localUri = "content://$id", remote = null,
            ),
        )
    }

    private suspend fun texts(id: String) = transcripts.get(id)!!.turns.map { it.text }
    private suspend fun find(query: String) = library.recordings.library(query).first().map { it.recording.id }
    private suspend fun learned() = words.words().first().map { it.change to it.timesUsed }

    @Test fun `editing a turn`() = runTest {
        add("a")
        library.say("a", "שלום", "דיברתי עם גמל אתמול")
        assertEquals(listOf(gmal), transcripts.editTurn("a", 1000, "דיברתי עם גמל אתמול", " דיברתי עם גב״ל אתמול "))
        val edited = transcripts.get("a")!!
        assertTrue(edited.edited)
        assertEquals("דיברתי עם גב״ל אתמול", edited.turns[1].text)
        assertEquals("דיברתי עם גמל אתמול", edited.turns[1].original)
        assertNull(edited.turns[0].original)
        assertEquals(listOf("a"), find("גב״ל"))
        assertEquals(emptyList<String>(), find("גמל"))
        assertEquals("nothing is learned unasked", emptyList<Any>(), learned())
    }

    @Test fun `the engine's text is kept through edits and can be put back`() = runTest {
        add("a")
        library.say("a", "one two three")
        transcripts.editTurn("a", 0, "one two three", "one too three")
        transcripts.editTurn("a", 0, "one too three", "one to three")
        assertEquals("one two three", transcripts.get("a")!!.turns.single().original)
        assertEquals(emptyList<WordChange>(), transcripts.editTurn("a", 0, "one to three", "one two three"))
        assertFalse(transcripts.get("a")!!.edited)
        assertEquals(transcript("a", "one two three"), transcripts.get("a"))
    }

    @Test fun `edits that are refused`() = runTest {
        add("a")
        library.say("a", "hello")
        assertNull("empty", transcripts.editTurn("a", 0, "hello", " \n"))
        assertNull("changed since", transcripts.editTurn("a", 0, "other", "x"))
        assertNull("no such turn", transcripts.editTurn("a", 5, "hello", "x"))
        assertNull("no such call", transcripts.editTurn("b", 0, "hello", "x"))
        assertEquals(transcript("a", "hello"), transcripts.get("a"))
    }

    @Test fun `learned words correct every new transcript`() = runTest {
        add("a", "b")
        words.learn(gmal)
        library.say("a", "הגמל אמר", "גמל, גמל!")
        assertEquals(listOf("הגב״ל אמר", "גב״ל, גב״ל!"), texts("a"))
        assertFalse(transcripts.get("a")!!.edited)
        assertEquals(listOf("a"), find("גב״ל"))
        assertEquals(emptyList<String>(), find("גמל"))
        library.say("b", "nothing here")
        assertEquals(listOf(gmal to 3), learned())
    }

    @Test fun `learning again replaces, forgetting removes`() = runTest {
        words.learn(WordChange("צה\"ל", "one"))
        words.learn(WordChange(" צה״ל ", "two"))
        assertEquals(listOf(WordChange("צה״ל", "two") to 0), learned())
        words.forget(words.words().first().single().id)
        assertEquals(emptyList<Any>(), learned())
    }

    @Test fun `rules that change nothing are refused`() = runTest {
        listOf("a" to "a", "a" to "A!", "צה\"ל" to "צה״ל", "" to "a", "a" to " ", "?" to "a").forEach { (from, to) ->
            words.learn(WordChange(from, to))
            assertEquals(Occurrences(0, 0), words.countExisting(WordChange(from, to)))
            assertEquals(Occurrences(0, 0), words.applyToExisting(WordChange(from, to)))
        }
        assertEquals(emptyList<Any>(), learned())
    }

    @Test fun `existing transcripts`() = runTest {
        add("a", "b", "c", "d")
        library.say("a", "הגמל, גמל", "וגמל")
        library.say("b", "גמלים")
        library.say("c", "גמל אחד", "גמל שני")
        transcripts.editTurn("c", 0, "גמל אחד", "גמל אחר")
        library.say("d", "גמל")
        transcripts.editTurn("d", 0, "גמל", "גמל כן")

        val before = listOf("a", "b", "c", "d").map { transcripts.get(it) }
        assertEquals(Occurrences(places = 4, calls = 2), words.countExisting(gmal))
        assertEquals("counting changes nothing", before, listOf("a", "b", "c", "d").map { transcripts.get(it) })

        assertEquals(Occurrences(places = 4, calls = 2), words.applyToExisting(gmal))
        assertEquals(listOf("הגב״ל, גב״ל", "וגב״ל"), texts("a"))
        assertFalse(transcripts.get("a")!!.edited)
        assertEquals(listOf("גמלים"), texts("b"))
        assertEquals("edited by hand", listOf("גמל אחר", "גב״ל שני"), texts("c"))
        assertEquals(listOf("גמל כן"), texts("d"))
        assertEquals(setOf("a", "c"), find("גב״ל").toSet())
        assertEquals(Occurrences(0, 0), words.applyToExisting(gmal))
    }

    @Test fun `existing expressions, in any writing`() = runTest {
        add("a", "b")
        library.say("a", "ליד בֵּית-ספר")
        library.say("b", "THE Parlay app 5G")
        assertEquals(Occurrences(1, 1), words.countExisting(WordChange("בית ספר", "ביה״ס")))
        assertEquals(Occurrences(1, 1), words.applyToExisting(WordChange("parlay APP 5g", "Parley")))
        assertEquals(listOf("THE Parley"), texts("b"))
    }

    @Test fun `many transcripts`() = runTest {
        val ids = (1..450).map { "r$it" }.toTypedArray()
        add(*ids)
        ids.forEach { library.say(it, "עם גמל", "bye") }
        assertEquals(Occurrences(450, 450), words.applyToExisting(gmal))
        assertEquals(450, find("גב״ל").size)
    }
}
