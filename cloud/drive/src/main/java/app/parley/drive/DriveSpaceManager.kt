package app.parley.drive

import android.app.PendingIntent
import android.os.SystemClock
import app.parley.core.BackupProblem
import app.parley.core.FreeUpPlan
import app.parley.core.KeepReason
import app.parley.core.Recording
import app.parley.core.RecordingRepository
import app.parley.core.SpaceManager
import app.parley.core.VerifyProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapMerge
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The only code in Parley that can lead to a file being deleted from the phone; see [SpaceManager] for who may call it.
 * A file is offered only when every check says yes. Anything unknown, missing or failed means it is kept.
 *
 * Android takes at most 2000 files in one delete dialog. A plan therefore stops at [batchSize] files, oldest calls first,
 * so one plan is always one dialog. It also stops after five minutes of checking. Files left over are in neither [FreeUpPlan.removable] nor [FreeUpPlan.kept], and the
 * next [verify] offers them.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class DriveSpaceManager(
    private val recordings: RecordingRepository,
    private val client: DriveClient,
    private val audio: PhoneAudio,
    private val removal: PhoneRemoval,
    private val batchSize: Int = 1000,
    private val now: () -> Instant = Instant::now,
    private val elapsedMs: () -> Long = SystemClock::elapsedRealtime,
) : SpaceManager {

    /** What the latest [verify] approved, by URI, and when it started. Nothing else gets a dialog. */
    private class Approval(val startedMs: Long, val files: Map<String, Recording>)

    @Volatile private var approval: Approval? = null

    override fun verify(olderThanDays: Int): Flow<VerifyProgress> = flow {
        approval = null
        val startedMs = elapsedMs()
        val newest = now() - Duration.ofDays(olderThanDays.coerceAtLeast(0).toLong())
        val removable = mutableListOf<Recording>()
        val kept = mutableMapOf<KeepReason, Int>()
        fun keep(why: KeepReason) = kept.merge(why, 1, Int::plus)

        val candidates = recordings.library().first().map { it.recording }.filter { it.localUri != null }
            .sortedBy { it.startedAt }
            .filter { r ->
                val why = when {
                    r.startedAt > newest -> KeepReason.TOO_RECENT
                    r.remote == null -> KeepReason.NOT_BACKED_UP
                    else -> null
                }
                if (why != null) keep(why)
                why == null
            }
        emit(VerifyProgress(0, candidates.size, null))

        var checked = 0
        val driveUnreachable = AtomicBoolean()
        candidates.asFlow()
            .flatMapMerge(PARALLEL_CHECKS) { r -> flow { emit(check(r, driveUnreachable)) } }
            // A check that takes long ends with what it has, while that is still fresh enough to act on.
            .takeWhile { removable.size < batchSize && elapsedMs() - startedMs < MAX_CHECK_MS }
            .collect { verdict ->
                when (verdict) {
                    is Verdict.Remove -> removable += verdict.recording
                    is Verdict.Keep -> keep(verdict.why)
                }
                emit(VerifyProgress(++checked, candidates.size, null))
            }

        removable.sortBy { it.startedAt }
        approval = Approval(startedMs, removable.associateBy { it.localUri!! })
        emit(VerifyProgress(checked, candidates.size, FreeUpPlan(removable.toList(), kept.toMap())))
    }

    private sealed interface Verdict {
        class Remove(val recording: Recording) : Verdict
        class Keep(val why: KeepReason) : Verdict
    }

    private suspend fun check(r: Recording, driveUnreachable: AtomicBoolean): Verdict {
        val uri = r.localUri
        val fileId = r.remote?.fileId
        if (uri == null || fileId == null || !removal.canRequest(uri)) return Verdict.Keep(KeepReason.UNREADABLE)
        if (driveUnreachable.get()) return Verdict.Keep(KeepReason.NOT_CHECKED)

        val inDrive = try {
            client.get(fileId)
        } catch (e: IOException) {
            // Without a connection or a sign-in every other file would only wait for the same failure.
            if ((e as? DriveException)?.problem != BackupProblem.OTHER) driveUnreachable.set(true)
            return Verdict.Keep(KeepReason.NOT_CHECKED)
        }
        if (inDrive == null || inDrive.id != fileId || inDrive.trashed != false || RecordingFile.recordingId(inDrive) != r.id)
            return Verdict.Keep(KeepReason.MISSING_IN_DRIVE)

        val onPhone = try {
            audio.fingerprint(r)
        } catch (_: LocalReadException) {
            return Verdict.Keep(KeepReason.UNREADABLE)
        }
        if (onPhone.size == 0L || !inDrive.holds(onPhone)) return Verdict.Keep(KeepReason.CONTENT_DIFFERS)
        return Verdict.Remove(r.copy(sizeBytes = onPhone.size))
    }

    /** Asks MediaStore about every file, so not for the main thread. */
    override fun deleteRequest(plan: FreeUpPlan): PendingIntent {
        val uris = plan.removable.map { requireNotNull(it.localUri) { "A recording without a local file" } }
        require(uris.isNotEmpty()) { "Nothing to remove" }
        val given = requireNotNull(approval) { "Nothing has been verified" }
        require(plan.removable.all { given.files[it.localUri] == it }) { "Only a plan from the latest verify() can be removed" }
        require(elapsedMs() - given.startedMs <= MAX_PLAN_AGE_MS) { "The plan is too old; verify again" }
        require(plan.removable.all(audio::isStill)) { "A file has changed its address; verify again" }
        return removal.deleteRequest(uris)
    }

    override suspend fun confirmRemoved(plan: FreeUpPlan): Long {
        val gone = withContext(Dispatchers.IO) { plan.removable.filter { r -> r.localUri?.let(removal::isGone) == true } }
        // The scan is what takes the local address of a missing file out of the catalogue.
        if (gone.isNotEmpty()) recordings.scan()
        return gone.sumOf { it.sizeBytes }
    }

    private companion object {
        const val PARALLEL_CHECKS = 4
        const val MAX_CHECK_MS = 5 * 60_000L
        const val MAX_PLAN_AGE_MS = 10 * 60_000L
    }
}
