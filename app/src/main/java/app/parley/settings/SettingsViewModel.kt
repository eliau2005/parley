package app.parley.settings

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.parley.AppGraph
import app.parley.activity.ActivityState
import app.parley.backup.BackupConnector
import app.parley.core.GeminiKeyCheck
import app.parley.core.LearnedWord
import app.parley.core.Settings
import app.parley.core.ThemeMode
import app.parley.core.TranscribeWhen
import app.parley.core.VoiceprintInfo
import app.parley.export.ExportState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The Gemini dialog: closed, open, checking a key with Google, or open with the reason the key was not accepted. */
sealed interface GeminiDialog {
    data object Closed : GeminiDialog
    data class Open(val checking: Boolean = false, val problem: GeminiKeyCheck? = null) : GeminiDialog
}

data class SettingsUiState(
    val loading: Boolean = true,
    val settings: Settings = Settings(),
    val activity: ActivityState = ActivityState(),
    val cloudOnly: Int = 0,
    val voices: VoiceprintInfo = VoiceprintInfo(false, 0, 0),
    val learnedWords: Int = 0,
    val geminiKeySet: Boolean = false,
    val geminiDialog: GeminiDialog = GeminiDialog.Closed,
    val transcribed: Int = 0,
    val export: ExportState = ExportState(),
)

class SettingsViewModel(private val graph: AppGraph) : ViewModel() {
    val connector = BackupConnector(graph)
    private var accepting: Job? = null
    private val geminiDialog = MutableStateFlow<GeminiDialog>(GeminiDialog.Closed)

    private data class Others(val words: List<LearnedWord>, val keySet: Boolean, val dialog: GeminiDialog, val export: ExportState)

    val state: StateFlow<SettingsUiState> = combine(
        graph.settings.settings, graph.activity.state, graph.recordings.stats(), graph.transcription.voiceprints(),
        combine(graph.words.words(), graph.transcription.geminiKeySet, geminiDialog, graph.export.state, ::Others),
    ) { settings, activity, stats, voices, (words, keySet, dialog, export) ->
        SettingsUiState(false, settings, activity, stats.cloudOnly, voices, words.size, keySet, dialog, stats.transcribed, export)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    fun setBackup(on: Boolean) {
        if (on && !graph.backup.state.value.connected) return connector.connect()
        changeBackup { it.copy(backupEnabled = on) }
        if (on) graph.backup.backUpNow()
    }

    fun setMetered(allowed: Boolean) = changeBackup { it.copy(backupOnMeteredNetwork = allowed) }
    fun backUpNow() = graph.backup.backUpNow()
    suspend fun folderIntent(): Intent? = graph.backup.folderIntent()

    fun disconnect() {
        graph.appScope.launch {
            graph.settings.update { it.copy(backupEnabled = false) }
            graph.backup.reschedule()
            graph.backup.disconnect()
        }
    }

    private fun changeBackup(change: (Settings) -> Settings) {
        viewModelScope.launch {
            graph.settings.update(change)
            graph.backup.reschedule()
        }
    }

    // All three go on when the screen closes: half a change would leave a folder that Parley can open but does not use.
    fun turnOnExport(folder: String, includeExisting: Boolean) {
        graph.appScope.launch { graph.export.turnOn(folder, includeExisting) }
    }
    fun moveExport(folder: String) { graph.appScope.launch { graph.export.moveTo(folder) } }
    fun turnOffExport() { graph.appScope.launch { graph.export.turnOff() } }
    fun retryExport() = graph.export.tryAgain()

    fun setTheme(mode: ThemeMode) = change { it.copy(theme = mode) }
    fun setDynamicColor(on: Boolean) = change { it.copy(dynamicColor = on) }
    fun setVoiceRecognition(on: Boolean) = change { it.copy(voiceRecognition = on) }

    /** Call log and contacts can name calls that are already here. */
    fun permissionsChanged() { graph.newCalls.start() }

    private fun change(change: (Settings) -> Settings) { viewModelScope.launch { graph.settings.update(change) } }

    fun setTranscribeWhen(choice: TranscribeWhen) {
        viewModelScope.launch { changeTranscription { it.copy(transcribeWhen = choice) } }
    }

    private suspend fun changeTranscription(change: (Settings) -> Settings) {
        graph.settings.update(change)
        graph.transcription.reschedule()
    }

    fun downloadModel(allowMetered: Boolean) = graph.transcription.downloadModels(allowMetered)
    fun cancelModelDownload() = graph.transcription.cancelModelDownload()
    fun deleteModel() { viewModelScope.launch { graph.transcription.deleteModels() } }
    fun forgetVoices() { viewModelScope.launch { graph.transcription.forgetVoiceprints() } }

    /** On is a consent of its own: the screen asks first. Without Gemini there is nothing to agree to. */
    fun setGeminiFromDrive(on: Boolean) {
        viewModelScope.launch { changeTranscription { it.copy(geminiFromDrive = on && it.geminiEnabled) } }
    }

    /** Turning Gemini on always goes through the dialog that says what is sent to Google. */
    fun setGemini(on: Boolean) {
        if (on) geminiDialog.value = GeminiDialog.Open()
        else viewModelScope.launch { changeTranscription(::withoutGemini) }
    }

    /** What was agreed about calls in Drive ends with Gemini, and is asked again next time. */
    private fun withoutGemini(settings: Settings) = settings.copy(geminiEnabled = false, geminiFromDrive = false)

    /** Also withdraws a key that is still being checked: nothing is stored or turned on after Cancel. */
    fun closeGeminiDialog() {
        accepting?.cancel()
        geminiDialog.value = GeminiDialog.Closed
    }

    /** [key] null keeps the one already stored. */
    fun acceptGemini(key: String?) {
        accepting?.cancel()
        accepting = viewModelScope.launch {
            if (key != null) {
                geminiDialog.value = GeminiDialog.Open(checking = true)
                val check = graph.transcription.setGeminiKey(key.trim())
                if (geminiDialog.value == GeminiDialog.Closed) return@launch
                if (check != GeminiKeyCheck.VALID) {
                    geminiDialog.value = GeminiDialog.Open(problem = check)
                    return@launch
                }
            }
            changeTranscription { withoutGemini(it).copy(geminiEnabled = true) }
            geminiDialog.value = GeminiDialog.Closed
        }
    }

    fun removeGeminiKey() {
        viewModelScope.launch {
            changeTranscription(::withoutGemini)
            graph.transcription.clearGeminiKey()
        }
    }
}
