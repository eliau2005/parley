package app.parley.fake

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.work.WorkerFactory
import app.parley.AppGraph
import app.parley.Hints
import app.parley.activity.ActivityMonitor
import app.parley.background.NetworkMonitor
import app.parley.background.NetworkStatus
import app.parley.background.NewCalls
import app.parley.core.Recording
import app.parley.core.Settings
import app.parley.export.ExportProblem
import app.parley.export.TranscriptExport
import app.parley.player.CallPlayer
import app.parley.player.PlayRequest
import app.parley.player.PlayerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlin.coroutines.EmptyCoroutineContext

/** The whole app in memory, for previews and tests. Every fake shows its state and records what was asked of it. */
@OptIn(UnstableApi::class)
class FakeAppGraph(
    context: Context,
    override val appScope: CoroutineScope,
    calls: List<Recording> = SampleData.calls,
    settings: Settings = Settings(onboardingDone = true, backupEnabled = true, callLanguages = setOf("he")),
    /** Whose sample conversation the transcripts have. */
    language: String = "he",
) : AppGraph {
    override val transcripts = FakeTranscripts(calls, language)
    override val recordings = FakeRecordings(calls, transcripts)
    override val settings = FakeSettings(settings)
    override val words = FakeWords()
    override val hints = FakeHints()
    override val backup = FakeBackup()
    override val space = FakeSpace(context, recordings)
    override val audio = FakeAudio()
    override val transcription = FakeTranscription(transcripts)
    override val player = FakePlayer()
    override val network = FakeNetwork()
    override val newCalls = NewCalls(this.settings, recordings, transcription, backup, appScope)
    override val activity = ActivityMonitor(transcription, backup, this.settings, recordings, network, appScope)
    override val updates = FakeUpdates()
    val exported = FakeExportStorage()
    val exportLedger = FakeExportLedger()
    val exportRuns = FakeExportSchedule()
    val exportProblems = mutableListOf<ExportProblem?>()
    override val export = TranscriptExport(
        this.settings, recordings, transcripts, exported, exportLedger, exportRuns, { exportProblems += it }, EmptyCoroutineContext,
    )
    override val audioSource = DataSource.Factory { error("Fakes play nothing") }
    override val workerFactories = emptyList<WorkerFactory>()
}

class FakeHints(override var correctingLinesSeen: Boolean = true, override var languagesSeen: Boolean = true, override var dismissedUpdate: String? = null) : Hints

class FakeNetwork : NetworkMonitor { override val status = MutableStateFlow(NetworkStatus(online = true, metered = false)) }

class FakePlayer : CallPlayer {
    override val state = MutableStateFlow(PlayerState())
    val requests = mutableListOf<Pair<PlayRequest, Long?>>()

    override fun play(request: PlayRequest, positionMs: Long?, untilMs: Long?) {
        requests += request to positionMs
        state.update {
            it.copy(recordingId = request.recordingId, title = request.title, playing = true, durationMs = request.durationMs,
                positionMs = positionMs ?: 0, untilMs = untilMs)
        }
    }
    override fun pause() = state.update { it.copy(playing = false) }
    override fun resume() = state.update { it.copy(playing = true) }
    override fun seekTo(positionMs: Long) = state.update { it.copy(positionMs = positionMs) }
    override fun setSpeed(speed: Float) = state.update { it.copy(speed = speed) }
    override fun close() { state.value = PlayerState() }
}
