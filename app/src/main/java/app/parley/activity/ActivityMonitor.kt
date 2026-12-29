package app.parley.activity

import app.parley.background.NetworkMonitor
import app.parley.background.NetworkStatus
import app.parley.core.BackupContent
import app.parley.core.BackupController
import app.parley.core.BackupProblem
import app.parley.core.BackupState
import app.parley.core.CallLanguages
import app.parley.core.LibraryStats
import app.parley.core.ModelState
import app.parley.core.RecordingRepository
import app.parley.core.Settings
import app.parley.core.SettingsRepository
import app.parley.core.TranscribeWhen
import app.parley.core.TranscriptionController
import app.parley.core.TranscriptionJob
import app.parley.core.TranscriptionState
import app.parley.core.WaitingFor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest

/** A run of transcriptions, counted from the moment the queue stopped being empty. */
data class Batch(
    val current: TranscriptionJob? = null, val finished: Int = 0, val queued: Int = 0, val waitingFor: WaitingFor? = null,
) {
    val position get() = finished + 1
    val total get() = finished + 1 + queued

    fun next(now: TranscriptionState): Batch = when {
        now.current == null && now.queued == 0 -> Batch()
        current != null && now.current?.recordingId != current.recordingId -> Batch(now.current, finished + 1, now.queued, now.waitingFor)
        else -> Batch(now.current, finished, now.queued, now.waitingFor)
    }
}

/** Everything going on in the background, as one picture for the status line and the Activity sheet. */
data class ActivityState(
    val batch: Batch = Batch(),
    val backup: BackupState = BackupState(),
    val backupEnabled: Boolean = false,
    val backupContent: BackupContent = BackupContent.RECORDINGS,
    val model: ModelState = ModelState.Ready,
    val callLanguages: Set<String> = emptySet(),
    val modelBytes: Long = 0,
    /** Of [modelBytes], what a download would still bring. */
    val modelBytesMissing: Long = 0,
    /** Downloading, but nothing has arrived for a while. */
    val modelStalled: Boolean = false,
    val network: NetworkStatus = NetworkStatus(online = true, metered = false),
    /** Calls with a copy in Drive, and calls whose only copy is on this phone. */
    val backedUp: Int = 0,
    val notBackedUp: Int = 0,
    val backupOnMetered: Boolean = false,
    val waitingFor: WaitingFor? = null,
    val waitingForTranscript: Int = 0,
    val automatic: Boolean = true,
) {
    val backsUpRecordings: Boolean get() = backupEnabled && backupContent.recordings

    /** 0..100 over the whole backup run, counting the files that are part-way. */
    val backupPercent: Int
        get() = if (backup.total == 0) 0
        else ((backup.done * 100 + backup.uploads.values.sum()) / backup.total).coerceIn(0, 100)

    /** Transcripts are coming from Drive. */
    val restoring: Boolean get() = backup.restore?.let { it.running && it.total > 0 } == true
    val restorePercent: Int get() = backup.restore?.takeIf { it.total > 0 }?.let { it.done * 100 / it.total } ?: 0

    val backupWaitsForWifi: Boolean get() = network.online && network.metered && !backupOnMetered

    /**
     * Calls wait although there is internet, because the network is metered: mobile data, or another phone's hotspot. Said
     * only when nothing else is going on; otherwise it would look as if Parley did nothing.
     */
    val backupWaits: Boolean
        get() = backsUpRecordings && backup.connected && notBackedUp > 0 && backupWaitsForWifi && problem == null &&
            batch.current == null && !backup.running && !restoring && model !is ModelState.Downloading

    /** What the user has to fix, if anything. Being offline is not a problem to report: backup waits by itself. */
    val problem: BackupProblem?
        get() = backup.problem.takeIf { backupEnabled && it != BackupProblem.NO_NETWORK }

    /** The download is held for Wi-Fi unless mobile data was allowed. */
    val modelWaitsForWifi: Boolean get() = modelStalled && (network.metered || !network.online)

    val needsModel: Boolean
        get() = automatic && waitingForTranscript > 0 && (model is ModelState.Missing || model is ModelState.Failed)

    /** Calls wait in the queue, and only the user can make the room they need. */
    val needsSpace: Boolean get() = batch.current == null && batch.queued > 0 && waitingFor == WaitingFor.STORAGE

    /** Calls wait in the queue, nothing is being done about them, and pressing a button would start them. */
    val couldStart: Boolean
        get() = model == ModelState.Ready && batch.current == null && batch.queued > 0 && when (waitingFor) {
            null, WaitingFor.MODEL, WaitingFor.CHARGING, WaitingFor.STORAGE -> true
            WaitingFor.NETWORK, WaitingFor.GEMINI_QUOTA, WaitingFor.SIGN_IN -> false
        }

    /** False when idle: then the library shows no status at all. */
    val worthShowing: Boolean
        get() = problem != null || batch.current != null || backup.running || restoring || model is ModelState.Downloading || needsModel || needsSpace || backupWaits
}

class ActivityMonitor(
    transcription: TranscriptionController,
    backup: BackupController,
    settings: SettingsRepository,
    recordings: RecordingRepository,
    network: NetworkMonitor,
    scope: CoroutineScope,
) {
    private val batches = transcription.state.runningFold(Batch()) { batch, now -> batch.next(now) }

    private data class Download(val model: ModelState, val stalled: Boolean, val onPhone: Long)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val downloads = combine(transcription.models, transcription.modelBytesOnPhone, ::Pair).transformLatest { (model, onPhone) ->
        emit(Download(model, stalled = false, onPhone))
        if (model is ModelState.Downloading) {
            delay(STALLED_AFTER_MS)
            emit(Download(model, stalled = true, onPhone))
        }
    }

    private val surroundings = combine(settings.settings, recordings.stats(), network.status, ::Surroundings)

    val state: StateFlow<ActivityState> =
        combine(batches, downloads, backup.state, surroundings) { batch, download, backupState, around ->
            val bytes = CallLanguages.bytes(around.settings.callLanguages)
            ActivityState(
                batch = batch, backup = backupState, backupEnabled = around.settings.backupEnabled,
                backupContent = around.settings.backupContent,
                model = download.model, modelBytes = bytes, modelBytesMissing = (bytes - download.onPhone).coerceAtLeast(0),
                modelStalled = download.stalled, callLanguages = around.settings.callLanguages,
                network = around.network, backedUp = around.stats.backedUp, notBackedUp = around.stats.notBackedUp,
                backupOnMetered = around.settings.backupOnMeteredNetwork, waitingFor = batch.waitingFor,
                waitingForTranscript = around.stats.notTranscribed,
                automatic = around.settings.transcribeWhen != TranscribeWhen.MANUAL,
            )
        }.stateIn(scope, SharingStarted.Lazily, ActivityState())

    private data class Surroundings(val settings: Settings, val stats: LibraryStats, val network: NetworkStatus)

    private companion object { const val STALLED_AFTER_MS = 3_000L }
}
