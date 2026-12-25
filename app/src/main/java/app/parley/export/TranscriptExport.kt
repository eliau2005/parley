package app.parley.export

import app.parley.core.RecordingRepository
import app.parley.core.SettingsRepository
import app.parley.core.TranscriptRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/** Why files are not being written. The transcripts themselves are in the library and are not affected. */
enum class ExportProblem { NO_ACCESS, FOLDER_GONE, NO_SPACE, OTHER }

class ExportException(val problem: ExportProblem, cause: Throwable? = null) : Exception(cause)

data class ExportProgress(val done: Int, val total: Int)

data class ExportState(
    val on: Boolean = false,
    /** As people know the folder; null when its app does not say. */
    val folderName: String? = null,
    val progress: ExportProgress? = null,
    val problem: ExportProblem? = null,
)

/** Where the files go. Everything but [keepAccess] and [giveUpAccess] may block, and fails only with [ExportException]. */
interface ExportStorage {
    /** Keeps the access that the user's choice of [folder] gave, also after a restart. */
    fun keepAccess(folder: String)
    fun giveUpAccess(folder: String)
    fun nameOf(folder: String): String?
    fun open(folder: String): ExportFolder
    /** Writes one file that the user has just named in Android's own dialog. */
    fun write(document: String, bytes: ByteArray)
}

interface ExportFolder {
    /** Replaces the earlier file of that name. Another app never finds half a file under [name]. */
    fun write(name: String, bytes: ByteArray)
}

/** What was already written, so that only what changed is written again. Writing can fail, with [ExportException]. */
interface ExportLedger {
    /** How the last run ended, kept so that it is told once and not again after every restart. */
    var problem: ExportProblem?
    /** Recording id to the digest of its file. */
    fun written(): Map<String, String>
    fun setWritten(recordingId: String, digest: String)
    fun forgetWritten()
    /** Recording id to when its transcript was made: those the user chose to leave out. */
    fun skipped(): Map<String, Long>
    /** Forgets everything and begins with [skipped]. */
    fun restart(skipped: Map<String, Long>)
}

interface ExportSchedule {
    /** After a moment, so that several changes in a row are written once. */
    fun soon()
    fun now()
    fun cancel()
}

/**
 * Keeps a JSON file of every transcript in a folder the user chose. It compares the whole library with what it wrote
 * before, so whatever changed a transcript, and whatever went wrong last time, the next run puts it right. It never
 * deletes a file except to put a newer one in its place, and it only reads the library.
 */
class TranscriptExport(
    private val settings: SettingsRepository,
    private val recordings: RecordingRepository,
    private val transcripts: TranscriptRepository,
    private val storage: ExportStorage,
    private val ledger: ExportLedger,
    private val schedule: ExportSchedule,
    /** Called when the problem changes; null when there is none any more. */
    private val tell: (ExportProblem?) -> Unit = {},
    private val io: CoroutineContext = Dispatchers.IO,
) {
    private val oneAtATime = Mutex()
    private val progress = MutableStateFlow<ExportProgress?>(null)
    private val problem by lazy { MutableStateFlow(ledger.problem) }
    private val folder = settings.settings.map { it.exportFolder }.distinctUntilChanged()

    val state: Flow<ExportState> = flow {
        emitAll(combine(folder.map { it to it?.let(storage::nameOf) }, progress, problem) { (folder, name), progress, problem ->
            if (folder == null) ExportState() else ExportState(true, name, progress, problem)
        })
    }.flowOn(io)

    /** [includeExisting] false leaves out the transcripts there are now, until such a call is transcribed again. */
    suspend fun turnOn(folder: String, includeExisting: Boolean) = locked {
        storage.keepAccess(folder)
        val left = if (includeExisting) emptyList() else transcripts.withWords().first()
        try {
            ledger.restart(left.mapNotNull { id -> transcripts.get(id)?.let { id to it.createdAt.toEpochMilli() } }.toMap())
        } catch (e: ExportException) {
            // Going on would export what the user left out. It stays off, and says why.
            storage.giveUpAccess(folder)
            return@locked settle(e.problem)
        }
        settle(null)
        settings.update { it.copy(exportFolder = folder) }
        schedule.now()
    }

    /**
     * Another folder, or the same one again after its access was lost. What was chosen about older transcripts stays, and
     * what was in the old folder is written to the new one too.
     */
    suspend fun moveTo(folder: String) {
        val old = settings.current().exportFolder ?: return
        storage.keepAccess(folder)
        // First, because it is what stops a run in the old folder.
        settings.update { it.copy(exportFolder = folder) }
        locked {
            if (folder != old) {
                try {
                    ledger.forgetWritten()
                } catch (e: ExportException) {
                    // The new folder would seem to have everything already, so the old one, which has it, stays.
                    settings.update { it.copy(exportFolder = old) }
                    storage.giveUpAccess(folder)
                    return@locked settle(e.problem)
                }
                storage.giveUpAccess(old)
            }
            settle(null)
        }
        schedule.now()
    }

    /** The files stay where they are. */
    suspend fun turnOff() {
        val old = settings.current().exportFolder ?: return
        settings.update { it.copy(exportFolder = null) }
        schedule.cancel()
        locked {
            storage.giveUpAccess(old)
            // Turning it on begins anew in any case.
            tidy { ledger.restart(emptyMap()) }
            settle(null)
        }
    }

    fun tryAgain() = schedule.now()

    /** For when Parley opens: finds what a run or a change just before the process ended has left. */
    suspend fun check() { if (settings.current().exportFolder != null) schedule.soon() }

    /** Schedules a run after every change that a file shows. Never returns. */
    suspend fun watch() = folder.collectLatest { folder ->
        if (folder == null) return@collectLatest
        val calls = recordings.library().map { items -> items.map { it.recording.run { listOf(id, contactName, number, durationMs, startedAt) } } }
            .distinctUntilChanged().flowOn(Dispatchers.Default)
        // What there is at first is not a change.
        merge(transcripts.withWords().drop(1), calls.drop(1)).conflate().collect {
            schedule.soon()
            // A new request replaces a waiting one. Without a pause, a long row of changes would hold it off for ever.
            delay(PAUSE_MS)
        }
    }

    /** False when it is worth trying again later. */
    suspend fun run(): Boolean = locked {
        val folder = settings.current().exportFolder ?: return@locked true
        val problem = try {
            writeChanged(folder)
        } catch (e: ExportException) {
            // When it is back it may be a new, empty one.
            if (e.problem == ExportProblem.FOLDER_GONE) tidy { ledger.forgetWritten() }
            e.problem
        } finally {
            progress.value = null
        }
        if (settings.current().exportFolder != folder) return@locked true
        settle(problem)
        problem == null || problem == ExportProblem.NO_ACCESS
    }

    private suspend fun writeChanged(folder: String): ExportProblem? {
        val target = storage.open(folder)
        val changed = changed()
        var problem: ExportProblem? = null
        changed.forEachIndexed { i, id ->
            currentCoroutineContext().ensureActive()
            if (settings.current().exportFolder != folder) return null
            progress.value = ExportProgress(i, changed.size)
            val file = fileOf(id) ?: return@forEachIndexed
            try {
                target.write(file.name, file.bytes)
                ledger.setWritten(id, file.digest)
            } catch (e: ExportException) {
                // One file that cannot be written must not hold up the others.
                if (e.problem != ExportProblem.OTHER) throw e
                problem = e.problem
            }
        }
        return problem
    }

    private suspend fun changed(): List<String> {
        val written = ledger.written()
        val skipped = ledger.skipped()
        return transcripts.withWords().first().filter { id ->
            currentCoroutineContext().ensureActive()
            val leftOut = skipped[id]?.let { it == transcripts.get(id)?.createdAt?.toEpochMilli() } ?: false
            !leftOut && fileOf(id)?.let { it.digest != written[id] } ?: false
        }
    }

    private suspend fun fileOf(recordingId: String): TranscriptFile? {
        val call = recordings.get(recordingId) ?: return null
        val transcript = transcripts.get(recordingId)?.takeIf { it.turns.isNotEmpty() } ?: return null
        return TranscriptFile.of(call, transcript)
    }

    /** Asked for by hand, for one call. Null when the file is there. */
    suspend fun saveOne(recordingId: String, document: String): ExportProblem? = withContext(io) {
        val file = fileOf(recordingId) ?: return@withContext ExportProblem.OTHER
        try {
            storage.write(document, file.bytes)
            null
        } catch (e: ExportException) {
            e.problem
        }
    }

    /** For what is better done, but must not stop anything when the disk is full. */
    private fun tidy(work: () -> Unit) = try { work() } catch (_: ExportException) { }

    private fun settle(now: ExportProblem?) {
        if (problem.value == now) return
        ledger.problem = now
        problem.value = now
        tell(now)
    }

    private suspend fun <T> locked(work: suspend () -> T): T = oneAtATime.withLock { withContext(io) { work() } }

    private companion object { const val PAUSE_MS = 15_000L }
}
