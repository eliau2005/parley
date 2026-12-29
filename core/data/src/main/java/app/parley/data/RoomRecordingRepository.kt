package app.parley.data

import app.parley.core.Direction
import app.parley.core.LibraryFilter
import app.parley.core.LibraryItem
import app.parley.core.LibraryStats
import app.parley.core.Party
import app.parley.core.Recording
import app.parley.core.RecordingRepository
import app.parley.core.RecordingsFolder
import app.parley.core.RemoteCopy
import app.parley.core.ScanResult
import app.parley.core.TranscriptStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.time.Instant

/** Below SQLite's limit on query arguments, and small enough that a cancelled search stops soon. */
private const val SNIPPET_BATCH = 200

internal class RoomRecordingRepository(
    private val dao: RecordingDao, private val scanner: Scanner, private val home: HomeCountry,
) : RecordingRepository {

    override fun library(query: String, filter: LibraryFilter, partyKey: String?): Flow<List<LibraryItem>> {
        val terms = SearchText.query(query)
        val items = if (terms.isEmpty()) {
            dao.library(filter, partyKey).map { rows -> rows.map { LibraryItem(it.toModel()) } }
        } else {
            dao.search(SearchText.match(terms), filter, partyKey).map { rows -> withSnippets(rows, terms) }
        }
        return items.distinctUntilChanged().flowOn(Dispatchers.Default)
    }

    private suspend fun withSnippets(rows: List<RecordingEntity>, terms: List<String>): List<LibraryItem> {
        val foundInSpeech = rows.filterNot { SearchText.matchesWho(terms, it.contactName, it.number) }
        val snippets = HashMap<String, String?>()
        foundInSpeech.chunked(SNIPPET_BATCH) { batch -> batch.map { it.id } }.forEach { ids ->
            dao.spokenText(ids).groupBy({ it.recordingId }, { it.text })
                .mapValuesTo(snippets) { (_, turns) -> SearchText.snippet(turns, terms) }
        }
        return rows.map { LibraryItem(it.toModel(), snippets[it.id]) }
    }

    override fun parties(): Flow<List<Party>> = dao.parties().map { rows ->
        rows.map { Party(it.key, it.name, it.number, it.calls, Instant.ofEpochMilli(it.lastCallAt)) }
    }.distinctUntilChanged()

    override fun stats(): Flow<LibraryStats> = dao.stats().distinctUntilChanged()

    override fun recording(id: String): Flow<Recording?> = dao.observe(id).map { it?.toModel() }.distinctUntilChanged()

    override suspend fun get(id: String): Recording? = dao.get(id)?.toModel()

    override suspend fun scan(about: RecordingsFolder?): ScanResult = scanner.scan(about)

    override suspend fun pinContact(id: String, name: String?, number: String?) =
        dao.pin(id, PhoneNumbers.nameOrNull(name), PhoneNumbers(home.get()).normalize(number))

    override suspend fun unpinContact(id: String) = dao.unpin(id)

    override suspend fun pendingBackup(): List<Recording> = dao.pendingBackup().map { it.toModel() }

    override suspend fun setRemote(id: String, remote: RemoteCopy?) = dao.setRemote(id, remote?.toEntity())

    override suspend fun addFromCloud(recording: Recording) {
        if (dao.insert(recording.toNewRow(home))) return
        recording.remote?.toEntity()?.let { dao.setRemoteIfNotLocal(recording.id, it.fileId, it.md5, it.sizeBytes, it.backedUpAt) }
    }

    override suspend fun pendingTranscription(): List<Recording> = dao.pendingTranscription().map { it.toModel() }

    override suspend fun setTranscriptStatus(id: String, status: TranscriptStatus) = dao.setTranscriptStatus(id, status)

    override suspend fun resetInterrupted() = dao.resetInterrupted()
}

/** The row for a call that this phone knows only from Drive. */
internal suspend fun Recording.toNewRow(home: HomeCountry): RecordingEntity {
    val name = PhoneNumbers.nameOrNull(contactName)
    // Written by any version of Parley, on any phone.
    val number = number?.let { PhoneNumbers(home.get()).renew(it) }
    return RecordingEntity(
        id = id,
        startedAt = startedAt.toEpochMilli(),
        direction = direction,
        app = app,
        contactName = name,
        number = number,
        partyKey = number ?: name,
        contactPinned = contactPinned,
        // The call log here may still tell a direction that was not known at the backup.
        identified = (name != null || number != null) && direction != Direction.UNKNOWN,
        durationMs = durationMs,
        sizeBytes = sizeBytes,
        // Only the scan knows what is on this phone, and only a saved transcript makes a call transcribed.
        localUri = null,
        remote = remote?.toEntity(),
    )
}
