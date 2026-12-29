package app.parley.settings

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.parley.AppGraph
import app.parley.activity.ActivityState
import app.parley.backup.BackupConnector
import app.parley.core.BackupContent
import app.parley.core.GeminiKeyCheck
import app.parley.core.GeminiModels
import app.parley.core.RecordingsFolder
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

enum class ModelList { LOADED, LOADING, UNREACHABLE }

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
    val geminiModels: GeminiModels = GeminiModels(),
    val modelList: ModelList = ModelList.LOADED,
)

class SettingsViewModel(private val graph: AppGraph) : ViewModel() {
    val connector = BackupConnector(graph)
    private var accepting: Job? = null
    private val geminiDialog = MutableStateFlow<GeminiDialog>(GeminiDialog.Closed)
    private val modelList = MutableStateFlow(ModelList.LOADED)

    val state: StateFlow<SettingsUiState> = combine(
        graph.settings.settings, graph.activity.state, graph.recordings.stats(), graph.transcription.voiceprints(),
        combine(graph.words.words(), graph.transcription.geminiKeySet, geminiDialog, graph.transcription.geminiModels, modelList) {
            words, keySet, dialog, models, list ->
            SettingsUiState(learnedWords = words.size, geminiKeySet = keySet, geminiDialog = dialog, geminiModels = models, modelList = list)
        }.combine(graph.export.state) { rest, export -> rest.copy(export = export) },
    ) { settings, activity, stats, voices, rest ->
        rest.copy(loading = false, settings = settings, activity = activity, cloudOnly = stats.cloudOnly, voices = voices,
            transcribed = stats.transcribed)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    fun setBackup(on: Boolean) {
        if (on && !graph.backup.state.value.connected) return connector.connect()
        changeBackup { it.copy(backupEnabled = on) }
        if (on) graph.backup.backUpNow()
    }

    fun setMetered(allowed: Boolean) = changeBackup { it.copy(backupOnMeteredNetwork = allowed) }
    fun setBackupContent(content: BackupContent) {
        viewModelScope.launch {
            graph.settings.update { it.copy(backupContent = content) }
            // Does nothing while backup is off.
            graph.backup.backUpNow()
        }
    }

    fun backUpNow() = graph.backup.backUpNow()
    /** It has begun by itself already, when the account was connected. This is for looking again. */
    fun restore() { graph.newCalls.startReadingDrive() }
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

    fun readFrom(folder: RecordingsFolder) = graph.newCalls.readFrom(folder)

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
    /** Outlives this screen, so that the models and the settings agree. */
    fun setCallLanguages(codes: Set<String>) {
        graph.hints.languagesSeen = true
        graph.appScope.launch {
            graph.settings.update { it.copy(callLanguages = codes) }
            graph.transcription.languagesChanged()
            graph.transcription.downloadModels(allowMetered = false)
        }
    }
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

    /** The last known list stays on screen meanwhile, and when Google cannot be reached. */
    fun refreshGeminiModels() {
        if (modelList.value == ModelList.LOADING) return
        modelList.value = ModelList.LOADING
        viewModelScope.launch {
            modelList.value = if (graph.transcription.refreshGeminiModels()) ModelList.LOADED else ModelList.UNREACHABLE
        }
    }

    /** [id] null leaves the choice to Parley. */
    fun setGeminiModel(id: String?) {
        viewModelScope.launch {
            graph.transcription.forgetGeminiRefusals()
            changeTranscription { it.copy(geminiModel = id) }
        }
    }

    /** Another key may not have the chosen model. */
    fun removeGeminiKey() {
        viewModelScope.launch {
            changeTranscription { withoutGemini(it).copy(geminiModel = null) }
            graph.transcription.clearGeminiKey()
        }
    }
}
