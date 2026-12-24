package app.parley.activity

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.parley.AppGraph
import app.parley.backup.BackupConnector
import app.parley.core.Recording
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

data class Upload(val call: Recording, val percent: Int)

data class ActivityUiState(
    val activity: ActivityState = ActivityState(),
    val transcribing: Recording? = null,
    val uploads: List<Upload> = emptyList(),
)

class ActivityViewModel(private val graph: AppGraph) : ViewModel() {
    val connector = BackupConnector(graph)

    // Progress ticks many times per call; the names behind the ids do not change that often.
    private val calls = mutableMapOf<String, Recording>()

    val state: StateFlow<ActivityUiState> = graph.activity.state.map { now ->
        ActivityUiState(
            now, now.batch.current?.let { call(it.recordingId) },
            now.backup.uploads.mapNotNull { (id, percent) -> call(id)?.let { Upload(it, percent) } },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ActivityUiState(graph.activity.state.value))

    private suspend fun call(id: String) = calls[id] ?: graph.recordings.get(id)?.also { calls[id] = it }

    fun stopTranscribing() = graph.transcription.cancelAll()
    fun transcribeMissing() = graph.transcription.transcribeAllMissing()
    fun downloadModel(allowMetered: Boolean) = graph.transcription.downloadModels(allowMetered)
    fun cancelModelDownload() = graph.transcription.cancelModelDownload()
    fun backUpNow() = graph.backup.backUpNow()
}
