package app.parley.drive

import app.parley.core.BackupProblem
import app.parley.core.Recording
import app.parley.core.RestoreState
import app.parley.drive.TranscriptFiles.InDrive
import app.parley.drive.TranscriptFiles.Winner

/**
 * Brings the transcripts in Drive that this phone does not know into the library, with or without a recording. It only reads
 * Drive. Cut short, it goes on with the rest the next time, because it asks each time what is missing.
 */
internal class TranscriptRestore(private val files: TranscriptFiles, private val status: BackupStatus) {
    /** [finished] is false when it was stopped. [problem] is the last one that concerned a single file; one of all is thrown. */
    class Result(val finished: Boolean, val problem: BackupProblem?)

    /** [backedUp] is the call as its recording in Drive has it, or null when there is no recording. */
    suspend fun run(goOn: suspend () -> Boolean, backedUp: (id: String) -> Recording?): Result {
        var state = RestoreState()
        var problem: BackupProblem? = null
        fun show(change: RestoreState) { state = change; status.update { it.copy(restore = change) } }
        show(state.copy(running = true))
        try {
            val waiting = files.list().filter { (id, found) -> !files.knows(files.onPhone(id), found) }
            show(state.copy(total = waiting.size))
            for ((id, found) in waiting) {
                if (!goOn()) return Result(false, problem)
                try {
                    val phone = files.onPhone(id)
                    when (val drive = files.look(id, phone, found)) {
                        is InDrive.Other -> if (settle(phone, drive, backedUp(id))) show(state.copy(restored = state.restored + 1))
                        InDrive.Damaged -> show(state.copy(damaged = state.damaged + 1))
                        InDrive.TooNew -> show(state.copy(tooNew = state.tooNew + 1))
                        is InDrive.Known, InDrive.Nothing -> Unit
                    }
                } catch (e: DriveException) {
                    if (e.problem != BackupProblem.OTHER) throw e
                    problem = e.problem
                }
                show(state.copy(done = state.done + 1))
            }
            show(state.copy(complete = problem == null))
            return Result(true, problem)
        } finally {
            files.save()
            show(state.copy(running = false))
        }
    }

    /** True when the phone has Drive's version now. What the phone has to send is for [TranscriptBackup]. */
    private suspend fun settle(phone: TranscriptFiles.OnPhone?, drive: InDrive.Other, backedUp: Recording?): Boolean {
        val winner = if (phone == null) Winner.DRIVE else files.whoWins(phone, drive)
        when (winner) {
            Winner.DRIVE -> return files.take(phone, drive, phone?.call ?: backedUp ?: drive.content.call)
            Winner.SAME, Winner.EACH_ITS_OWN -> files.remember(phone!!, drive.file.id, drive.md5)
            Winner.PHONE, Winner.BOTH -> Unit
        }
        return false
    }
}
