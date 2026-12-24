package app.parley.drive

import app.parley.core.BackupProblem
import app.parley.core.BackupState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.time.Instant

/** The state shown to the user, seeded from and kept in step with [DriveStore]. */
internal class BackupStatus(private val store: DriveStore) {
    private val flow = MutableStateFlow(fromStore())
    val state: StateFlow<BackupState> = flow.asStateFlow()

    fun update(change: (BackupState) -> BackupState) = flow.update(change)

    /** Changes what is remembered, then shows it. */
    fun remember(change: (DriveMemory) -> DriveMemory) {
        store.update(change)
        val saved = fromStore()
        flow.update { it.copy(connected = saved.connected, accountEmail = saved.accountEmail, lastSuccessAt = saved.lastSuccessAt) }
    }

    /** Shows [problem], and keeps it for the next process when there is a connected account it concerns. */
    fun report(problem: BackupProblem?) {
        if (problem != BackupProblem.NO_NETWORK && store.memory.connected) store.update { it.copy(problem = problem) }
        flow.update { it.copy(problem = problem) }
    }

    /** Drive has just accepted the account, whatever was wrong with it before. */
    fun accountWorks() {
        if (needsAccount) report(null)
    }

    /** A problem only a successful call to Drive can disprove, not a run that had nothing to do. */
    val needsAccount: Boolean get() = store.memory.problem in ACCOUNT_PROBLEMS

    private companion object { val ACCOUNT_PROBLEMS = setOf(BackupProblem.NEEDS_SIGN_IN, BackupProblem.NOT_CONFIGURED) }

    private fun fromStore() = store.memory.let {
        BackupState(connected = it.connected, accountEmail = it.accountEmail, lastSuccessAt = it.lastSuccessAtMs?.let(Instant::ofEpochMilli),
            problem = it.problem)
    }
}
