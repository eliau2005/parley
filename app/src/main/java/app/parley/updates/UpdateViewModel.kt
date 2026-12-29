package app.parley.updates

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.parley.AppGraph
import app.parley.core.AppUpdate
import app.parley.core.InstallStep
import app.parley.core.UpdateProblem
import app.parley.core.UpdateStage
import app.parley.core.UpdateState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class UpdateUiState(
    val now: UpdateState = UpdateState(),
    val automatic: Boolean = true,
    /** The banner was closed, until Parley is opened again. */
    val closed: Boolean = false,
    /** "Don't show this again" was ticked in the banner that is still open, so that it can be taken back. */
    val muted: Boolean = false,
    /** Between the user's tap and Android's question; copying the file takes a moment. */
    val installing: Boolean = false,
    /** "Download now" was tapped, and nothing has happened since: there may be no connection. */
    val downloadAsked: Boolean = false,
    /** Android's question, or its permission screen, that the screen should open next. */
    val step: InstallStep? = null,
    /** Why the last tap on Update led nowhere, until it was said. */
    val failure: UpdateProblem? = null,
) {
    val supported get() = now.supported
    val ready get() = now.stage == UpdateStage.READY

    /** The update that the banner in the library is about, if any. */
    val forBanner: AppUpdate? get() = now.update?.takeIf { supported && !closed && (automatic || muted) }

    /** True only when the file really will come without another tap. */
    val downloadsByItself get() = automatic && now.stage == UpdateStage.AVAILABLE && now.problem == null
}

/** Away for less than this, such as in Telegram or in Android's settings, is not opening Parley again. */
private const val STILL_OPEN_MS = 10 * 60_000L

/** [UpdateController.install][app.parley.core.UpdateController.install] is reached only from [install], a tap on "Update". */
class UpdateViewModel(private val graph: AppGraph, private val clock: () -> Long = SystemClock::elapsedRealtime) : ViewModel() {
    private data class Local(
        val closed: Boolean = false, val muted: Boolean = false, val installing: Boolean = false, val askedAt: UpdateState? = null,
        val step: InstallStep? = null, val failure: UpdateProblem? = null,
    )

    private val updates = graph.updates
    private val local = MutableStateFlow(Local())
    private var looking: Job? = null
    private var leftAt: Long? = null

    val state: StateFlow<UpdateUiState> = combine(updates.state, graph.settings.settings, local) { now, settings, local ->
        UpdateUiState(now, settings.checkForUpdates, local.closed, local.muted, local.installing, local.askedAt == now, local.step, local.failure)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UpdateUiState())

    fun checkNow() { viewModelScope.launch { updates.checkNow() } }

    fun setAutomatic(on: Boolean) {
        viewModelScope.launch {
            graph.settings.update { it.copy(checkForUpdates = on) }
            updates.reschedule()
        }
    }

    fun download() {
        local.update { it.copy(askedAt = updates.state.value) }
        updates.download(allowMetered = true)
    }

    fun install() {
        if (local.value.installing) return
        local.update { it.copy(installing = true, failure = null) }
        viewModelScope.launch {
            val step = updates.install()
            local.update {
                if (step == InstallStep.Failed) it.copy(installing = false, failure = updates.state.value.problem ?: UpdateProblem.OTHER)
                else it.copy(installing = false, step = step)
            }
        }
    }

    /** Back from Android's switch. The user asked for the update before going there, so it goes on when it was turned on. */
    fun permissionAnswered(allowed: Boolean) { if (allowed) install() }

    fun stepTaken() = local.update { it.copy(step = null) }
    fun failureSaid() = local.update { it.copy(failure = null) }
    fun couldNotOpen() = local.update { it.copy(failure = UpdateProblem.OTHER) }

    /** Parley came to the front. The banner may show itself again, and GitHub is asked as soon as there is a connection. */
    fun opened() {
        if (leftAt?.let { clock() - it < STILL_OPEN_MS } != true) local.update { it.copy(closed = false, muted = false) }
        looking?.cancel()
        looking = viewModelScope.launch {
            graph.network.status.first { it.online }
            updates.opened()
        }
    }

    fun left() {
        leftAt = clock()
        looking?.cancel()
    }

    /** Until Parley is opened the next time. */
    fun closeBanner() = local.update { it.copy(closed = true) }

    /** The same as the switch in Settings, which is where it can be turned on again. */
    fun mute(on: Boolean) {
        local.update { it.copy(muted = on) }
        setAutomatic(!on)
    }
}
