package app.parley.drive

import app.parley.core.BackupProblem
import app.parley.core.RecordingRepository
import app.parley.core.Settings
import app.parley.core.SettingsRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.time.Instant

/** One backup run: uploads what is waiting of what the user chose, one file at a time. */
internal class BackupRunner(
    private val recordings: RecordingRepository,
    private val settings: SettingsRepository,
    private val client: DriveClient,
    private val store: DriveStore,
    private val status: BackupStatus,
    private val uploader: Uploader,
    private val reconciler: Reconciler,
    private val transcripts: TranscriptBackup,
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
            var ofRestore: BackupProblem? = null
            if (reconcileFirst || store.memory.restorePending) {
                ofRestore = reconciler.reconcile { !isStopped() && mayRun() }
                status.accountWorks()
            }
            val folders = DriveFolders(client, store)
            // First, because they are small: recordings can take hours, or fill the Drive.
            val ofTranscripts = transcripts.run(folders) { !isStopped() && mayRun { it.backsUpTranscripts } }
            val problem = uploadRecordings(folders, isStopped) ?: ofTranscripts ?: ofRestore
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
    private suspend fun uploadRecordings(folders: DriveFolders, isStopped: () -> Boolean): BackupProblem? {
        val before = status.state.value.total
        val tried = mutableSetOf<String>()
        var problem: BackupProblem? = null
        while (mayRun { it.backsUpRecordings }) {
            // Read again after each round, for calls recorded meanwhile.
            val waiting = recordings.pendingBackup().filter { it.id !in tried }
            if (waiting.isEmpty()) return problem
            status.update { it.copy(total = before + tried.size + waiting.size) }
            for (r in waiting) {
                if (isStopped() || !mayRun { it.backsUpRecordings }) return problem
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
        return problem
    }

    private suspend fun mayRun(wanted: (Settings) -> Boolean = { it.backupEnabled }) =
        store.memory.connected && wanted(settings.current())

    // Trying again by itself helps only where nothing is asked of the user.
    private fun outcome(problem: BackupProblem?) = when (problem) {
        BackupProblem.NO_NETWORK, BackupProblem.OTHER -> Outcome.TRY_AGAIN
        else -> Outcome.FINISHED
    }
}
