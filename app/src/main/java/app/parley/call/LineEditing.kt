package app.parley.call

import androidx.lifecycle.SavedStateHandle
import app.parley.AppGraph
import app.parley.core.Occurrences
import app.parley.core.Turn
import app.parley.core.WordChange
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class DraftProblem {
    /** The line reads differently now. Saving again replaces the new text. */
    CHANGED,
    /** There is no such line any more, for example after transcribing again. */
    GONE,
    FAILED,
}

/** A line being corrected. [expected] is what it said when the editing began. */
@Serializable
data class LineDraft(
    val startMs: Long, val endMs: Long, val expected: String, val text: String, val problem: DraftProblem? = null,
) {
    /** What would be saved: a line of speech is one paragraph, so a line break typed by Enter becomes a space. */
    val cleaned: String get() = text.trim().replace(Regex("""\s*\n\s*"""), " ")
    val changed: Boolean get() = cleaned != expected
    val canSave: Boolean get() = cleaned.isNotEmpty() && problem != DraftProblem.GONE
}

/** One question: write [change] like this from now on? */
data class Lesson(
    val change: WordChange,
    val answer: Answer? = null,
    val working: Boolean = false,
    /** Places in calls already transcribed that have the old word; known after [Answer.ALWAYS]. */
    val existing: Occurrences? = null,
    val fixed: Occurrences? = null,
) {
    enum class Answer { ALWAYS, ONLY_HERE }

    val offersMore: Boolean get() = existing != null && existing.places > 0
}

data class Undo(val startMs: Long, val now: String, val before: String)

data class Notice(val kind: Kind, val undo: Undo? = null) {
    enum class Kind { SAVED, SAVED_AND_LEARNED, RESTORED, LINE_CHANGED }
}

data class EditUiState(
    val draft: LineDraft? = null,
    val lessons: List<Lesson> = emptyList(),
    val notice: Notice? = null,
)

/**
 * Correcting lines of one call, and what Parley may learn from it. Learning happens only on [always]. Writes run in the
 * app's scope: leaving the screen right after Save must not lose the correction.
 */
class LineEditing(private val graph: AppGraph, private val callId: String, private val saved: SavedStateHandle) {
    private val _state = MutableStateFlow(EditUiState(draft = saved.get<String>(DRAFT)?.let { Json.decodeFromString(it) }))
    val state = _state.asStateFlow()
    private var saving = false

    private fun setDraft(draft: LineDraft?) {
        saved[DRAFT] = draft?.let { Json.encodeToString(it) }
        _state.update { it.copy(draft = draft) }
    }

    fun begin(turn: Turn) = setDraft(LineDraft(turn.startMs, turn.endMs, expected = turn.text, text = turn.text))
    fun type(text: String) { _state.value.draft?.let { setDraft(it.copy(text = text)) } }
    fun cancel() = setDraft(null)

    fun save() {
        val draft = _state.value.draft ?: return
        if (saving || !draft.canSave) return
        if (!draft.changed) return cancel()
        saving = true
        graph.appScope.launch {
            try {
                val changes = graph.transcripts.editTurn(callId, draft.startMs, draft.expected, draft.cleaned)
                if (changes == null) keepDraft(draft.startMs) else {
                    setDraft(null)
                    val undo = Undo(draft.startMs, now = draft.cleaned, before = draft.expected)
                    _state.update { it.copy(lessons = changes.map(::Lesson), notice = Notice(Notice.Kind.SAVED, undo)) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.value.draft?.let { setDraft(it.copy(problem = DraftProblem.FAILED)) }
            } finally {
                saving = false
            }
        }
    }

    private suspend fun keepDraft(startMs: Long) {
        val current = graph.transcripts.get(callId)?.turns?.find { it.startMs == startMs }
        val draft = _state.value.draft ?: return
        setDraft(
            if (current == null) draft.copy(problem = DraftProblem.GONE)
            else draft.copy(expected = current.text, endMs = current.endMs, problem = DraftProblem.CHANGED),
        )
    }

    fun restoreOriginal(turn: Turn) {
        val original = turn.original ?: return
        rewrite(Undo(turn.startMs, now = turn.text, before = original)) {
            Notice(Notice.Kind.RESTORED, Undo(turn.startMs, now = original, before = turn.text))
        }
    }

    fun undo() {
        val undo = _state.value.notice?.undo ?: return
        rewrite(undo) { null }
    }

    fun noticeShown() = _state.update { it.copy(notice = null) }

    private fun rewrite(change: Undo, whenDone: () -> Notice?) {
        graph.appScope.launch {
            val done = try {
                graph.transcripts.editTurn(callId, change.startMs, change.now, change.before) != null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            _state.update { it.copy(notice = if (done) whenDone() else Notice(Notice.Kind.LINE_CHANGED)) }
        }
    }

    fun always(change: WordChange) = teach(change) {
        graph.words.learn(change)
        _state.update { it.copy(notice = it.notice?.copy(kind = Notice.Kind.SAVED_AND_LEARNED)) }
        val existing = graph.words.countExisting(change)
        it.copy(answer = Lesson.Answer.ALWAYS, existing = existing)
    }

    fun onlyHere(change: WordChange) {
        replace(change) { it.copy(answer = Lesson.Answer.ONLY_HERE) }
        closeWhenAnswered()
    }

    fun fixExisting(change: WordChange) = teach(change) { it.copy(fixed = graph.words.applyToExisting(change)) }

    /** Whatever was not answered stays "only here". */
    fun closeLessons() = _state.update { it.copy(lessons = emptyList()) }

    private fun teach(change: WordChange, step: suspend (Lesson) -> Lesson) {
        val lesson = _state.value.lessons.find { it.change == change } ?: return
        if (lesson.working) return
        replace(change) { it.copy(working = true) }
        graph.appScope.launch {
            val next = try {
                step(lesson)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The question stays as it was and can be answered again.
                lesson
            }
            replace(change) { next.copy(working = false) }
            closeWhenAnswered()
        }
    }

    private fun replace(change: WordChange, with: (Lesson) -> Lesson) =
        _state.update { s -> s.copy(lessons = s.lessons.map { if (it.change == change) with(it) else it }) }

    private fun closeWhenAnswered() {
        if (_state.value.lessons.all { it.answer != null && !it.working && !it.offersMore }) closeLessons()
    }

    private companion object { const val DRAFT = "draft" }
}
