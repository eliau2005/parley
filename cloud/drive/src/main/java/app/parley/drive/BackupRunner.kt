package app.parley.drive

import app.parley.core.BackupProblem
import app.parley.core.RecordingRepository
import app.parley.core.SettingsRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.time.Instant

/** One backup run: uploads what is waiting, one recording at a time. */
internal class BackupRunner(
    private val recordings: RecordingRepository,
    private val settings: SettingsRepository,
    private val client: DriveClient,
    private val store: DriveStore,
    private val status: BackupStatus,
    private val uploader: Uploader,
    private val reconciler: Reconciler,
    private val now: () -> Instant = Instant::now,
) {
    enum class Outcome { FINISHED, TRY_AGAIN }

    private val lock = Mutex()

    /** Waits for a run at work and keeps the next one out, for what must not see a half-done upload or account. */
    suspend fun <T> alone(block: suspend () -> T): T = lock.withLock { block() }

    // The lock keeps the scheduled run and "back up now" from uploading the same recording side by side.
    suspend fun run(reconcileFirst: Boolean, isStopped: () -> Boolean): Outcome = lock.withLock {
        if (!mayRun()) return Outcome.FINISHED
        status.update { it.copy(running = true, uploads = emptyMap(), done = 0, total = 0) }
        try {
            if (reconcileFirst) {
                reconciler.reconcile()
                status.accountWorks()
            }
            val problem = uploadAll(isStopped)
            if (problem != null) {
                status.report(problem)
            } else if (!isStopped() && !status.needsAccount) {
                status.report(null)
                status.remember { it.copy(lastSuccessAtMs = now().toEpochMilli()) }
            }
            outcome(problem)
        } catch (e: IOException) {
            val problem = (e as? DriveException)?.problem ?: BackupProblem.OTHER
            status.report(problem)
            outcome(problem)
        } finally {
            status.update { it.copy(running = false, uploads = emptyMap()) }
        }
    }

    /** Returns the last problem that concerned a single recording. One that concerns them all is thrown. */
    private suspend fun uploadAll(isStopped: () -> Boolean): BackupProblem? {
        val folders = DriveFolders(client, store)
        val tried = mutableSetOf<String>()
        var problem: BackupProblem? = null
        while (true) {
            // Read again after each round, for calls recorded meanwhile.
            val waiting = recordings.pendingBackup().filter { it.id !in tried }
            if (waiting.isEmpty()) return problem
            status.update { it.copy(total = tried.size + waiting.size) }
            for (r in waiting) {
                if (isStopped() || !mayRun()) return problem
                tried += r.id
                try {
                    status.update { it.copy(uploads = mapOf(r.id to 0)) }
                    val copy = uploader.upload(r, folders) { percent -> status.update { it.copy(uploads = mapOf(r.id to percent)) } }
                    status.accountWorks()
                    recordings.setRemote(r.id, copy)
                    uploader.forgetSession(r.id)
                    status.update { it.copy(done = it.done + 1) }
                } catch (_: LocalReadException) {
                    problem = BackupProblem.OTHER
                } catch (e: DriveException) {
                    if (e.problem != BackupProblem.OTHER) throw e
                    problem = e.problem
                }
            }
        }
    }

    private suspend fun mayRun() = store.memory.connected && settings.current().backupEnabled

    // Trying again by itself helps only where nothing is asked of the user.
    private fun outcome(problem: BackupProblem?) = when (problem) {
        BackupProblem.NO_NETWORK, BackupProblem.OTHER -> Outcome.TRY_AGAIN
        else -> Outcome.FINISHED
    }
}
