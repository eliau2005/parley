package app.parley.freeup

import android.app.PendingIntent
import android.os.SystemClock
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.parley.AppGraph
import app.parley.backup.BackupConnector
import app.parley.core.BackupProblem
import app.parley.core.FreeUpPlan
import app.parley.core.KeepReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import kotlin.coroutines.CoroutineContext

enum class FileAge(val days: Int) { ANY(0), MONTH(30), THREE_MONTHS(90) }

sealed interface FreeUpStep {
    data object Loading : FreeUpStep
    /** There is no copy to rely on until backup is on. */
    data object BackupOff : FreeUpStep
    data class Checking(val checked: Int, val total: Int) : FreeUpStep
    data class CannotCheck(val problem: BackupProblem) : FreeUpStep
    /** [checked] is below [total] when the check ran out of time; the rest is neither removable nor kept. */
    data class Verified(val plan: FreeUpPlan, val checked: Int, val total: Int) : FreeUpStep
    /** Android's own confirmation is on screen, or its answer is being looked at. */
    data object Removing : FreeUpStep
    data class Done(val bytes: Long) : FreeUpStep
}

/** The part of a plan for recordings of [age]; the younger ones move to what stays. */
fun FreeUpPlan.olderThan(age: FileAge, at: Instant): FreeUpPlan {
    val (old, recent) = removable.partition { it.startedAt <= at.minus(Duration.ofDays(age.days.toLong())) }
    return if (recent.isEmpty()) this else FreeUpPlan(old, kept + (KeepReason.TOO_RECENT to recent.size + (kept[KeepReason.TOO_RECENT] ?: 0)))
}

data class FreeUpUiState(val age: FileAge = FileAge.MONTH, val step: FreeUpStep = FreeUpStep.Loading)

/**
 * Removing local audio, one step at a time. The delete request exists only as the answer to [remove], which the button
 * calls, and only for a plan that was verified in Drive moments ago; an older plan is verified again instead.
 */
class FreeUpViewModel(
    private val graph: AppGraph,
    private val saved: SavedStateHandle,
    /** Time since boot: changing the phone's clock must not make an old plan look fresh. */
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val io: CoroutineContext = Dispatchers.IO,
) : ViewModel() {
    val connector = BackupConnector(graph)

    private val age = saved.getStateFlow(AGE, FileAge.MONTH)
    private val step = MutableStateFlow<FreeUpStep>(FreeUpStep.Loading)
    val state: StateFlow<FreeUpUiState> = combine(age, step) { age, step -> FreeUpUiState(age, step.forAge(age)) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, FreeUpUiState())

    private val _deleteRequests = Channel<PendingIntent>(Channel.BUFFERED)
    /** Android's delete dialog, to be shown now. */
    val deleteRequests = _deleteRequests.receiveAsFlow()

    private var checking: Job? = null
    /** What Android's dialog is asking about, and the whole check it was chosen from. */
    private var asked: Pair<FreeUpPlan, FreeUpStep.Verified>? = null
    private var checkStartedAt = 0L
    /** Ages are counted from the check, so the plan on screen cannot grow between looking and pressing. */
    private var checkedOn = Instant.EPOCH

    private fun FreeUpStep.forAge(age: FileAge) = if (this is FreeUpStep.Verified) copy(plan = plan.olderThan(age, checkedOn)) else this

    init {
        viewModelScope.launch {
            combine(graph.settings.settings, graph.backup.state) { settings, backup ->
                when {
                    !settings.backupEnabled -> FreeUpStep.BackupOff
                    !backup.connected || backup.problem == BackupProblem.NEEDS_SIGN_IN ->
                        FreeUpStep.CannotCheck(BackupProblem.NEEDS_SIGN_IN)
                    else -> null
                }
            }.distinctUntilChanged().collect { obstacle ->
                if (obstacle == null) check() else {
                    checking?.cancel()
                    step.value = obstacle
                }
            }
        }
        viewModelScope.launch {
            graph.network.status.map { it.online }.distinctUntilChanged().collect { online ->
                if (online && step.value == FreeUpStep.CannotCheck(BackupProblem.NO_NETWORK)) check()
            }
        }
    }

    /** Every age was checked already; this only chooses among the results. */
    fun choose(age: FileAge) { if (step.value != FreeUpStep.Removing) saved[AGE] = age }

    /** Only reads. Compares the phone's files with what Drive holds at this moment. */
    fun check() {
        checking?.cancel()
        if (!graph.network.status.value.online) {
            step.value = FreeUpStep.CannotCheck(BackupProblem.NO_NETWORK)
            return
        }
        checkStartedAt = now()
        checkedOn = Instant.now()
        step.value = FreeUpStep.Checking(0, 0)
        checking = viewModelScope.launch {
            try {
                graph.space.verify(olderThanDays = 0).collect { progress ->
                    val plan = progress.plan
                    step.value = if (plan == null) FreeUpStep.Checking(progress.checked, progress.total) else FreeUpStep.Verified(plan, progress.checked, progress.total)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                step.value = FreeUpStep.CannotCheck(graph.backup.state.value.problem ?: BackupProblem.OTHER)
            }
        }
    }

    /** The user pressed the button. */
    fun remove() {
        val all = step.value as? FreeUpStep.Verified ?: return
        val plan = all.plan.olderThan(age.value, checkedOn)
        if (plan.removable.isEmpty()) return
        if (now() - checkStartedAt >= PLAN_VALID_MS) return check()
        step.value = FreeUpStep.Removing
        viewModelScope.launch {
            try {
                val dialog = withContext(io) { graph.space.deleteRequest(plan) }
                asked = plan to all
                _deleteRequests.send(dialog)
            } catch (_: IllegalArgumentException) {
                // The space manager has its own idea of a valid plan, and it has the last word.
                check()
            }
        }
    }

    fun onDeleteDialogClosed(confirmed: Boolean) {
        // After process death the plan is gone. The new check that started with this screen shows what is left.
        val (plan, all) = asked ?: return
        asked = null
        graph.appScope.launch {
            // Looked at even after "Deny": what is really gone decides, not which button was reported.
            val freed = graph.space.confirmRemoved(plan)
            step.value = if (freed == 0L && !confirmed) all else FreeUpStep.Done(freed)
        }
    }

    private companion object {
        const val AGE = "age"
        /** The check itself may take five minutes, and the space manager refuses a plan ten minutes after its start. */
        const val PLAN_VALID_MS = 8 * 60_000L
    }
}
