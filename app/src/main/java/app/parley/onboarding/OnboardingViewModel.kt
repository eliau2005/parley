package app.parley.onboarding

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.parley.AppGraph
import app.parley.activity.ActivityState
import app.parley.backup.BackupConnector
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class OnboardingStep { WELCOME, LANGUAGES, PERMISSIONS, MODEL, BACKUP }

data class OnboardingUiState(
    val step: OnboardingStep = OnboardingStep.WELCOME,
    val activity: ActivityState = ActivityState(),
    val connected: Boolean = false,
    /** Of the user's calls. */
    val languages: Set<String> = emptySet(),
)

/** [suggested]: the call languages to begin with. */
class OnboardingViewModel(
    private val graph: AppGraph, private val saved: SavedStateHandle, suggested: Set<String> = emptySet(),
) : ViewModel() {
    val connector = BackupConnector(graph)
    private val step = saved.getStateFlow(STEP, OnboardingStep.WELCOME)
    private val languages = saved.getStateFlow(LANGUAGES, ArrayList(suggested))

    val state: StateFlow<OnboardingUiState> = combine(step, languages, graph.activity.state) { step, languages, activity ->
        OnboardingUiState(step, activity, activity.backupEnabled && activity.backup.connected, languages.toSet())
    }.stateIn(viewModelScope, SharingStarted.Eagerly, OnboardingUiState(step.value, languages = languages.value.toSet()))

    fun setLanguages(codes: Set<String>) { saved[LANGUAGES] = ArrayList(codes) }

    fun next() {
        if (step.value == OnboardingStep.LANGUAGES) {
            if (languages.value.isEmpty()) return
            keepLanguages()
        }
        if (step.value == OnboardingStep.entries.last()) finish()
        else saved[STEP] = OnboardingStep.entries[step.value.ordinal + 1]
    }

    fun back() { if (step.value.ordinal > 0) saved[STEP] = OnboardingStep.entries[step.value.ordinal - 1] }
    fun downloadModel(allowMetered: Boolean) = graph.transcription.downloadModels(allowMetered)
    fun cancelModelDownload() = graph.transcription.cancelModelDownload()

    /** From here on the next step knows what to download. Outlives this screen, so that the models and the settings agree. */
    private fun keepLanguages() {
        graph.hints.languagesSeen = true
        val chosen = languages.value.toSet()
        graph.appScope.launch {
            if (graph.settings.current().callLanguages == chosen) return@launch
            graph.settings.update { it.copy(callLanguages = chosen) }
            graph.transcription.languagesChanged()
        }
    }

    /** The first look at the phone's recordings starts here, so the library fills while it opens. */
    private fun finish() {
        viewModelScope.launch {
            graph.settings.update { it.copy(onboardingDone = true) }
            graph.newCalls.look()
        }
    }

    private companion object {
        const val STEP = "step"
        const val LANGUAGES = "languages"
    }
}
