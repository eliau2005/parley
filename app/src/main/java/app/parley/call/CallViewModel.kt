package app.parley.call

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.parley.AppGraph
import app.parley.R
import app.parley.activity.ActivityState
import app.parley.core.AudioLocation
import app.parley.core.Engine
import app.parley.core.ModelState
import app.parley.core.NewCallAge
import app.parley.core.Recording
import app.parley.core.Speaker
import app.parley.core.TranscribeWhen
import app.parley.core.Transcript
import app.parley.core.TranscriptStatus
import app.parley.core.TranscriptionFailure
import app.parley.core.TranscriptionJob
import app.parley.core.TranscriptionState
import app.parley.core.Turn
import app.parley.core.WaitingFor
import app.parley.export.ExportProblem
import app.parley.player.PlayRequest
import app.parley.player.PlayerProblem
import app.parley.player.PlayerState
import app.parley.ui.common.containsAll
import app.parley.ui.common.matchRanges
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant

data class CallUiState(
    val loading: Boolean = true,
    /** Null after loading means there is no such call any more. */
    val recording: Recording? = null,
    val transcript: Transcript? = null,
    val job: TranscriptionJob? = null,
    val waitingFor: WaitingFor? = null,
    /** Why the last attempt gave nothing new. */
    val failure: TranscriptionFailure? = null,
    val activity: ActivityState = ActivityState(),
    val geminiAvailable: Boolean = false,
    /** Voice recognition is on but has not learned the user's voice. */
    val myVoiceUnknown: Boolean = false,
    val search: CallSearch? = null,
    val transcribeWhen: TranscribeWhen = TranscribeWhen.AFTER_CALL,
) {
    val modelReady: Boolean get() = activity.model == ModelState.Ready
    val busy: Boolean
        get() = job != null || recording?.transcriptStatus == TranscriptStatus.QUEUED ||
            recording?.transcriptStatus == TranscriptStatus.RUNNING
    val hasAudio: Boolean get() = recording != null && recording.location != AudioLocation.MISSING

    /** Drive-only audio cannot be reached right now. */
    val offline: Boolean get() = recording?.location == AudioLocation.CLOUD_ONLY && !activity.network.online
    val canTranscribe: Boolean get() = hasAudio && !busy && !offline
}

val Transcript.sidesKnown: Boolean get() = turns.any { it.speaker == Speaker.ME || it.speaker == Speaker.OTHER }

/** Two voices were told apart, but not which one is the user's. */
val Transcript.asksWhoIsMe: Boolean get() = turns.any { it.speaker == Speaker.VOICE_1 || it.speaker == Speaker.VOICE_2 }

/** Search inside one call. [matches] are indexes of turns; [selected] is an index into [matches]. */
data class CallSearch(val query: String = "", val matches: List<Int> = emptyList(), val selected: Int = 0) {
    val turn: Int? get() = matches.getOrNull(selected)
}

/** Lines with every word of [query]; when the words are spread over several lines, the lines with any of them. */
fun searchTurns(turns: List<Turn>, query: String): List<Int> =
    turns.indices.filter { containsAll(turns[it].text, query) }
        .ifEmpty { turns.indices.filter { matchRanges(turns[it].text, query).isNotEmpty() } }

/** The line being spoken at [positionMs], or the last one before a silence. Null before the first. */
fun lineAt(turns: List<Turn>, positionMs: Long): Int? {
    val after = turns.binarySearchBy(positionMs) { it.startMs }.let { if (it >= 0) it + 1 else -it - 1 }
    return (after - 1).takeIf { it >= 0 }
}

class CallViewModel(
    private val graph: AppGraph,
    private val callId: String,
    private val saved: SavedStateHandle,
    openAt: String? = null,
) : ViewModel() {
    init { if (QUERY !in saved) saved[QUERY] = openAt }

    val editing = LineEditing(graph, callId, saved)

    private val _hint = MutableStateFlow(!graph.hints.correctingLinesSeen)
    /** Whether to say, for the first and only time, that lines can be corrected. */
    val hint = _hint.asStateFlow()

    private val query = saved.getStateFlow<String?>(QUERY, null)
    private val selected = saved.getStateFlow(SELECTED, 0)

    private data class Content(val transcript: Transcript?, val search: CallSearch?)
    private data class Work(val state: TranscriptionState, val gemini: Boolean, val myVoiceUnknown: Boolean, val transcribeWhen: TranscribeWhen)

    // Apart from the rest, so that progress ticks do not search the call again.
    private val content = combine(graph.transcripts.transcript(callId), query) { transcript, query ->
        val shown = transcript?.takeIf { it.turns.isNotEmpty() }
        Content(shown, query?.let { CallSearch(it, searchTurns(shown?.turns.orEmpty(), it)) })
    }.flowOn(Dispatchers.Default)

    private val work = combine(
        graph.transcription.state, graph.transcription.geminiKeySet, graph.transcription.voiceprints(), graph.settings.settings,
    ) { state, gemini, voices, settings -> Work(state, gemini, settings.voiceRecognition && !voices.ownerLearned, settings.transcribeWhen) }

    val state: StateFlow<CallUiState> = combine(
        graph.recordings.recording(callId), content, selected, work, graph.activity.state,
    ) { recording, content, selected, work, activity ->
        CallUiState(
            loading = false, recording = recording, transcript = content.transcript,
            job = work.state.current?.takeIf { it.recordingId == callId }, waitingFor = work.state.waitingFor,
            failure = work.state.failures[callId], activity = activity, geminiAvailable = work.gemini,
            myVoiceUnknown = work.myVoiceUnknown, transcribeWhen = work.transcribeWhen,
            search = content.search?.run { copy(selected = if (matches.isEmpty()) 0 else selected.mod(matches.size)) },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CallUiState())

    /** This call's playback, or a stopped player when another call is loaded. */
    val player: StateFlow<PlayerState> = graph.player.state.map { it.forThisCall() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), graph.player.state.value.forThisCall())

    private fun PlayerState.forThisCall() = if (recordingId == callId) this else PlayerState(speed = speed)

    init {
        // The file may have left the phone since the last scan. The library has to know before Gemini is asked for again,
        // because audio from Drive needs a yes of its own.
        viewModelScope.launch {
            graph.transcription.state.map { it.failures[callId] }.distinctUntilChanged()
                .filter { it == TranscriptionFailure.GEMINI_OTHER }.collect { graph.newCalls.start() }
        }
    }

    fun openSearch() { saved[QUERY] = "" }
    fun closeSearch() { saved[QUERY] = null }

    fun search(text: String) {
        saved[SELECTED] = 0
        saved[QUERY] = text
    }

    fun nextMatch(step: Int) { saved[SELECTED] = (state.value.search?.selected ?: 0) + step }

    fun playPause(title: String) = if (player.value.playing) graph.player.pause() else play(title, null)

    /** Seen once is enough, even if the call is closed without a tap. */
    fun hintShown() { graph.hints.correctingLinesSeen = true }
    fun closeHint() { _hint.value = false }

    fun play(title: String, fromMs: Long?, untilMs: Long? = null) {
        val recording = state.value.recording ?: return
        val uri = graph.audio.playbackUri(recording) ?: return
        graph.player.play(PlayRequest(recording.id, uri, title, recording.durationMs), fromMs, untilMs)
    }

    /** Seeking a call that is not loaded yet starts it there: there is no paused position to move. */
    fun seek(title: String, toMs: Long) = if (player.value.recordingId == null) play(title, toMs) else graph.player.seekTo(toMs)
    fun pause() = graph.player.pause()
    fun setSpeed(speed: Float) = graph.player.setSpeed(speed)

    fun transcribe(engine: Engine) = graph.transcription.transcribe(callId, engine)
    fun transcribeIn(language: String) = graph.transcription.transcribe(callId, Engine.ON_DEVICE, language)

    /** Starts the call that waits, in whatever way it would have been transcribed. */
    fun transcribeNow() = graph.transcription.transcribe(callId)

    /** One press for both: the call waits in the queue, which goes on by itself when the model has arrived. */
    fun getModelAndTranscribe() {
        transcribe(Engine.ON_DEVICE)
        downloadModel(allowMetered = false)
    }

    fun downloadModel(allowMetered: Boolean) = graph.transcription.downloadModels(allowMetered)
    fun cancelModelDownload() = graph.transcription.cancelModelDownload()

    private val _saved = MutableStateFlow<SavedFile?>(null)
    /** How writing the file ended, until it has been said. */
    val savedFile = _saved.asStateFlow()
    fun savedFileShown() { _saved.value = null }

    /** [document] is the file the user has just named. Finishes even when the call is closed meanwhile. */
    fun saveAsFile(document: String) { graph.appScope.launch { _saved.value = SavedFile(graph.export.saveOne(callId, document)) } }

    fun swapSides() = graph.transcription.swapSpeakers(callId)
    fun identifyMe(voice: Speaker) = graph.transcription.identifyMe(callId, voice)

    fun pinContact(name: String?, number: String?) { viewModelScope.launch { graph.recordings.pinContact(callId, name, number) } }

    fun unpinContact() {
        viewModelScope.launch {
            graph.recordings.unpinContact(callId)
            graph.newCalls.start()
        }
    }

    private companion object {
        const val QUERY = "query"
        const val SELECTED = "selected"
    }
}

data class SavedFile(val problem: ExportProblem?)

/** Why this call has no transcript although nothing went wrong, and nothing is waiting or running. */
fun whyNotTranscribed(state: CallUiState, now: Instant): Int = when {
    state.offline -> R.string.not_transcribed_offline
    !state.modelReady -> R.string.not_transcribed_no_model
    state.transcribeWhen == TranscribeWhen.MANUAL -> R.string.not_transcribed_manual
    state.transcribeWhen == TranscribeWhen.WHILE_CHARGING -> R.string.not_transcribed_charging
    state.recording != null && state.recording.startedAt < now - NewCallAge -> R.string.not_transcribed_older
    else -> R.string.not_transcribed_text
}

/** What to say in the player when the audio cannot be played, if anything. */
fun audioTrouble(state: CallUiState, player: PlayerState): AudioTrouble? = when {
    !state.hasAudio -> AudioTrouble.MISSING
    state.offline -> AudioTrouble.OFFLINE
    player.problem == null -> null
    // Audio on the phone needs no internet, so being offline is not why it failed.
    state.recording?.location != AudioLocation.CLOUD_ONLY -> AudioTrouble.FAILED
    // Online again: what stopped it is over, and it can be played.
    player.problem == PlayerProblem.OFFLINE -> null
    else -> AudioTrouble.NOT_IN_DRIVE
}

/** [NOT_IN_DRIVE]: Drive did not give the file, as happens when another Google account holds it. */
enum class AudioTrouble { MISSING, OFFLINE, NOT_IN_DRIVE, FAILED }
