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

enum class OnboardingStep { WELCOME, PERMISSIONS, MODEL, BACKUP }

data class OnboardingUiState(
    val step: OnboardingStep = OnboardingStep.WELCOME,
    val activity: ActivityState = ActivityState(),
    val connected: Boolean = false,
)

class OnboardingViewModel(private val graph: AppGraph, private val saved: SavedStateHandle) : ViewModel() {
    val connector = BackupConnector(graph)
    private val step = saved.getStateFlow(STEP, OnboardingStep.WELCOME)

    val state: StateFlow<OnboardingUiState> = combine(step, graph.activity.state) { step, activity ->
        OnboardingUiState(step, activity, activity.backupEnabled && activity.backup.connected)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, OnboardingUiState(step.value))

    fun next() {
        if (step.value == OnboardingStep.entries.last()) finish()
        else saved[STEP] = OnboardingStep.entries[step.value.ordinal + 1]
    }

    fun back() { if (step.value.ordinal > 0) saved[STEP] = OnboardingStep.entries[step.value.ordinal - 1] }
    fun downloadModel(allowMetered: Boolean) = graph.transcription.downloadModels(allowMetered)
    fun cancelModelDownload() = graph.transcription.cancelModelDownload()

    /** The first look at the phone's recordings starts here, so the library fills while it opens. */
    private fun finish() {
        viewModelScope.launch {
            graph.settings.update { it.copy(onboardingDone = true) }
            graph.newCalls.look()
        }
    }

    private companion object { const val STEP = "step" }
}
