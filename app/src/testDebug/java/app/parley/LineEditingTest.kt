package app.parley

import androidx.lifecycle.SavedStateHandle
import app.parley.call.CallViewModel
import app.parley.call.DraftProblem
import app.parley.call.Lesson
import app.parley.call.LineEditing
import app.parley.call.Notice
import app.parley.core.Occurrences
import app.parley.core.WordChange
import app.parley.fake.FakeAppGraph
import app.parley.settings.WordsViewModel
import app.parley.ui.common.embolden
import app.parley.ui.common.isolate
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class LineEditingTest {
    @get:Rule val main = MainDispatcherRule()

    private val graph by lazy { FakeAppGraph(RuntimeEnvironment.getApplication(), MainScope()) }
    private val saved = SavedStateHandle()
    private val editing by lazy { LineEditing(graph, CALL, saved) }
    private val state get() = editing.state.value
    private fun line(index: Int = 1) = graph.transcripts.all.value.getValue(CALL).turns[index]
    private val change = WordChange("בדיוק", "ממש")

    private fun correct() {
        editing.begin(line())
        editing.type(line().text.replace(change.from, change.to))
        editing.save()
    }

    @Test fun `a corrected line keeps the engine's text, and undo makes it untouched again`() {
        val before = line().text
        correct()
        assertEquals(before, line().original)
        assertNull(state.draft)
        assertEquals(Notice.Kind.SAVED, state.notice?.kind)
        editing.undo()
        assertEquals(before to null, line().text to line().original)
        assertNull(state.notice)
    }

    @Test fun `restoring the original can itself be undone`() {
        correct()
        val corrected = line().text
        editing.restoreOriginal(line())
        assertNull(line().original)
        editing.undo()
        assertEquals(corrected, line().text)
        assertNotNull(line().original)
    }

    @Test fun `Enter becomes a space and loses nothing`() {
        editing.begin(line())
        editing.type(" first \n second\n\nthird ")
        editing.save()
        assertEquals("first second third", line().text)
    }

    @Test fun `an empty line cannot be saved, and an unchanged one just closes`() {
        val before = line()
        editing.begin(before)
        editing.type("  \n ")
        assertFalse(state.draft!!.canSave)
        editing.save()
        assertNotNull(state.draft)
        editing.type(before.text)
        editing.save()
        assertEquals(null to null, state.draft to state.notice)
        assertEquals(before, line())
    }

    @Test fun `the draft survives process death`() {
        editing.begin(line())
        editing.type("half a corr")
        assertEquals("half a corr", LineEditing(graph, CALL, saved).state.value.draft?.text)
        editing.cancel()
        assertNull(LineEditing(graph, CALL, saved).state.value.draft)
    }

    @Test fun `when the line changed meanwhile the draft stays, says so, and can be saved over it`() = runTest {
        editing.begin(line())
        editing.type("mine")
        graph.transcripts.editTurn(CALL, line().startMs, line().text, "theirs")
        editing.save()
        assertEquals("theirs", line().text)
        assertEquals(Triple("mine", "theirs", DraftProblem.CHANGED), state.draft!!.run { Triple(text, expected, problem) })
        assertTrue(state.lessons.isEmpty() && state.notice == null)
        editing.save()
        assertEquals("mine", line().text)
    }

    @Test fun `when the line is gone the draft stays to be copied`() {
        editing.begin(line())
        editing.type("mine")
        graph.transcripts.all.value = emptyMap()
        editing.save()
        assertEquals("mine" to DraftProblem.GONE, state.draft!!.text to state.draft!!.problem)
        assertFalse(state.draft!!.canSave)
    }

    @Test fun `nothing is learned without a tap`() {
        correct()
        assertEquals(listOf(change), state.lessons.map { it.change })
        editing.closeLessons()
        correctAnotherAndSayOnlyHere()
        assertTrue(graph.words.all.value.isEmpty())
        assertTrue(state.lessons.isEmpty())
    }

    private fun correctAnotherAndSayOnlyHere() {
        editing.begin(line(2))
        editing.type(line(2).text.replace("ארבע", "חמש"))
        editing.save()
        editing.onlyHere(state.lessons.single().change)
    }

    @Test fun `always learns, and with nothing more to offer the question closes`() {
        correct()
        editing.always(change)
        assertEquals(listOf(change), graph.words.all.value.map { it.change })
        assertTrue(state.lessons.isEmpty())
        assertEquals(Notice.Kind.SAVED_AND_LEARNED, state.notice?.kind)
        assertTrue(graph.words.applied.isEmpty())
    }

    @Test fun `calls already transcribed are fixed only on a second tap, and the real number is shown`() {
        graph.words.existing = Occurrences(7, 4)
        correct()
        editing.always(change)
        val offer = state.lessons.single()
        assertEquals(Lesson.Answer.ALWAYS to Occurrences(7, 4), offer.answer to offer.existing)
        assertTrue(graph.words.applied.isEmpty())
        graph.words.existing = Occurrences(6, 3)
        editing.fixExisting(change)
        assertEquals(listOf(change), graph.words.applied)
        assertEquals(Occurrences(6, 3), state.lessons.single().fixed)
    }

    @Test fun `a rewritten sentence asks nothing`() {
        editing.begin(line())
        editing.type("something else altogether")
        editing.save()
        assertTrue(state.lessons.isEmpty())
        assertEquals(Notice.Kind.SAVED, state.notice?.kind)
    }

    @Test fun `one line is played to its end only`() = runTest {
        val viewModel = main.use(CallViewModel(graph, CALL, SavedStateHandle()))
        viewModel.state.first { it.recording != null }
        viewModel.play("Noa", line().startMs, line().endMs)
        assertEquals(line().endMs, graph.player.state.value.untilMs)
    }

    @Test fun `the tip is shown in one call only`() {
        graph.hints.correctingLinesSeen = false
        val first = main.use(CallViewModel(graph, CALL, SavedStateHandle()))
        assertTrue(first.hint.value)
        first.hintShown()
        assertTrue("it does not vanish while being read", first.hint.value)
        assertFalse(main.use(CallViewModel(graph, CALL, SavedStateHandle())).hint.value)
    }

    @Test fun `a removed word can be put back`() = runTest {
        graph.words.learn(change)
        val viewModel = main.use(WordsViewModel(graph))
        val word = viewModel.state.first { it.words.isNotEmpty() }.words.single()
        viewModel.remove(word)
        assertTrue(graph.words.all.value.isEmpty())
        viewModel.putBack(word)
        assertEquals(change, graph.words.all.value.single().change)
    }

    @Test fun `words are bold even with quotes inside or when they repeat`() {
        val (to, from) = "גב״ל" to "גמל"
        val text = embolden("לכתוב ${isolate(to)} במקום ${isolate(from)}?", listOf(to, from))
        assertEquals(listOf(to, from).map(::isolate).toSet(), text.spanStyles.map { text.text.substring(it.start, it.end) }.toSet())
    }

    private companion object { const val CALL = "call-1.ogg" }
}
