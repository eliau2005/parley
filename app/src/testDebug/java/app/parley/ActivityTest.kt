package app.parley

import app.parley.activity.ActivityState
import app.parley.activity.Batch
import app.parley.background.NetworkStatus
import app.parley.core.BackupContent
import app.parley.core.BackupProblem
import app.parley.core.BackupState
import app.parley.core.ModelState
import app.parley.core.RestoreState
import app.parley.core.TranscriptionJob
import app.parley.core.TranscriptionPhase
import app.parley.core.TranscriptionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityTest {
    private fun working(id: String, queued: Int, percent: Int = 0) =
        TranscriptionState(TranscriptionJob(id, TranscriptionPhase.LISTENING, percent), queued)

    @Test fun `a batch counts finished calls and starts over when the queue is empty`() {
        var batch = Batch()
        fun after(state: TranscriptionState): Pair<Int, Int> { batch = batch.next(state); return batch.position to batch.total }
        assertEquals(1 to 3, after(working("a", 2)))
        assertEquals(1 to 3, after(working("a", 2, percent = 60)))
        assertEquals(2 to 3, after(working("b", 1)))
        after(TranscriptionState(queued = 1))
        assertEquals("a pause between two calls counts once", 3 to 3, after(working("c", 0)))
        after(TranscriptionState())
        assertEquals(1 to 1, after(working("d", 0)))
    }

    @Test fun `nothing is shown when idle, offline, or for a backup that is off`() {
        assertFalse(ActivityState().worthShowing)
        assertFalse(ActivityState(backupEnabled = true, backup = BackupState(problem = BackupProblem.NO_NETWORK)).worthShowing)
        assertNull(ActivityState(backup = BackupState(problem = BackupProblem.NEEDS_SIGN_IN)).problem)
        assertTrue(ActivityState(backupEnabled = true, backup = BackupState(problem = BackupProblem.NEEDS_SIGN_IN)).worthShowing)
    }

    @Test fun `waiting for unmetered Wi-Fi is said only when calls wait and nothing else is going on`() {
        val metered = ActivityState(
            backupEnabled = true, backup = BackupState(connected = true), notBackedUp = 3, network = NetworkStatus(online = true, metered = true),
        )
        assertTrue(metered.backupWaits && metered.worthShowing)
        listOf(
            metered.copy(notBackedUp = 0), metered.copy(backupEnabled = false), metered.copy(backupContent = BackupContent.TRANSCRIPTS),
            metered.copy(backupOnMetered = true),
            metered.copy(network = NetworkStatus(online = true, metered = false)),
            metered.copy(network = NetworkStatus(online = false, metered = true)),
            metered.copy(batch = Batch().next(working("a", 0))), metered.copy(backup = BackupState(connected = true, running = true)),
            metered.copy(backup = BackupState(connected = true, problem = BackupProblem.NEEDS_SIGN_IN)),
        ).forEach { assertFalse(it.toString(), it.backupWaits) }
    }

    @Test fun `a missing model matters only when calls are waiting for it`() {
        assertFalse(ActivityState(model = ModelState.Missing).needsModel)
        assertTrue(ActivityState(model = ModelState.Missing, waitingForTranscript = 1).needsModel)
        assertFalse(ActivityState(model = ModelState.Missing, waitingForTranscript = 1, automatic = false).needsModel)
    }

    @Test fun `a restore is shown once there is something to restore`() {
        fun during(restore: RestoreState?) = ActivityState(backupEnabled = true, backup = BackupState(connected = true, restore = restore))
        listOf(null, RestoreState(running = true), RestoreState(done = 3, total = 3, complete = true)).forEach { assertFalse(during(it).worthShowing) }
        val now = during(RestoreState(running = true, done = 1, total = 4))
        assertTrue(now.worthShowing)
        assertEquals(25, now.restorePercent)
    }

    @Test fun `backup percent includes files that are part-way`() {
        assertEquals(40, ActivityState(backup = BackupState(running = true, done = 1, total = 4, uploads = mapOf("a" to 60))).backupPercent)
        assertEquals(0, ActivityState(backup = BackupState(running = true)).backupPercent)
    }
}
