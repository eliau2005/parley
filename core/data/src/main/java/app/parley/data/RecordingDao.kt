package app.parley.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import app.parley.core.Direction
import app.parley.core.LibraryFilter
import app.parley.core.LibraryStats
import app.parley.core.TranscriptStatus
import kotlinx.coroutines.flow.Flow

internal data class PartyRow(val key: String, val name: String?, val number: String?, val calls: Int, val lastCallAt: Long)

internal data class SpokenText(val recordingId: String, val text: String)

private const val SELECTED = """
    (:partyKey IS NULL OR partyKey = :partyKey) AND CASE :filter
        WHEN 'INCOMING' THEN direction = 'INCOMING'
        WHEN 'OUTGOING' THEN direction = 'OUTGOING'
        WHEN 'MESSENGERS' THEN app != 'PHONE'
        WHEN 'TRANSCRIBED' THEN transcriptStatus = 'DONE'
        WHEN 'NOT_BACKED_UP' THEN localUri IS NOT NULL AND remote_fileId IS NULL
        WHEN 'CLOUD_ONLY' THEN localUri IS NULL AND remote_fileId IS NOT NULL
        ELSE 1 END
"""

/**
 * Updates touch only their own columns: the scan, the backup and the transcription change the same rows at the same time,
 * and writing whole rows back would undo each other's work.
 */
@Dao
internal interface RecordingDao {
    @Query("SELECT * FROM recordings WHERE $SELECTED ORDER BY startedAt DESC, id DESC")
    fun library(filter: LibraryFilter, partyKey: String?): Flow<List<RecordingEntity>>

    @Query(
        """SELECT * FROM recordings WHERE rowId IN (SELECT rowid FROM search WHERE search MATCH :match) AND $SELECTED
        ORDER BY startedAt DESC, id DESC""",
    )
    fun search(match: String, filter: LibraryFilter, partyKey: String?): Flow<List<RecordingEntity>>

    @Query("SELECT recordingId, text FROM turns WHERE recordingId IN (:ids) ORDER BY recordingId, position")
    suspend fun spokenText(ids: List<String>): List<SpokenText>

    @Query(
        """SELECT partyKey AS `key`, number, COUNT(*) AS calls, MAX(startedAt) AS lastCallAt,
            (SELECT n.contactName FROM recordings n WHERE n.partyKey = r.partyKey AND n.contactName IS NOT NULL
                ORDER BY n.startedAt DESC LIMIT 1) AS name
        FROM recordings r WHERE partyKey IS NOT NULL GROUP BY partyKey ORDER BY lastCallAt DESC""",
    )
    fun parties(): Flow<List<PartyRow>>

    @Query(
        """SELECT COUNT(*) AS recordings,
            COALESCE(SUM(CASE WHEN localUri IS NOT NULL THEN sizeBytes END), 0) AS localBytes,
            COALESCE(SUM(remote_fileId IS NOT NULL), 0) AS backedUp,
            COALESCE(SUM(remote_fileId IS NOT NULL AND localUri IS NULL), 0) AS cloudOnly,
            COALESCE(SUM(transcriptStatus = 'DONE'), 0) AS transcribed,
            COALESCE(SUM(remote_fileId IS NULL AND localUri IS NOT NULL), 0) AS notBackedUp,
            COALESCE(SUM(transcriptStatus NOT IN ('DONE', 'NO_SPEECH')
                AND (remote_fileId IS NOT NULL OR localUri IS NOT NULL)), 0) AS notTranscribed
        FROM recordings""",
    )
    fun stats(): Flow<LibraryStats>

    @Query("SELECT * FROM recordings WHERE id = :id")
    fun observe(id: String): Flow<RecordingEntity?>

    @Query("SELECT * FROM recordings WHERE id = :id")
    suspend fun get(id: String): RecordingEntity?

    @Query("SELECT * FROM recordings")
    suspend fun all(): List<RecordingEntity>

    @Query("SELECT * FROM recordings WHERE localUri IS NOT NULL AND remote_fileId IS NULL ORDER BY startedAt, id")
    suspend fun pendingBackup(): List<RecordingEntity>

    @Query(
        """SELECT * FROM recordings WHERE transcriptStatus IN ('NONE', 'QUEUED')
        AND (localUri IS NOT NULL OR remote_fileId IS NOT NULL) ORDER BY startedAt DESC, id DESC""",
    )
    suspend fun pendingTranscription(): List<RecordingEntity>

    @Query("UPDATE recordings SET transcriptStatus = :status WHERE id = :id")
    suspend fun setTranscriptStatus(id: String, status: TranscriptStatus)

    @Query("UPDATE recordings SET transcriptStatus = 'QUEUED' WHERE transcriptStatus = 'RUNNING'")
    suspend fun resetInterrupted()

    @Query(
        """UPDATE recordings SET remote_fileId = :fileId, remote_md5 = :md5, remote_sizeBytes = :sizeBytes,
        remote_backedUpAt = :backedUpAt WHERE id = :id""",
    )
    suspend fun setRemote(id: String, fileId: String?, md5: String?, sizeBytes: Long?, backedUpAt: Long?)

    suspend fun setRemote(id: String, remote: RemoteEntity?) =
        setRemote(id, remote?.fileId, remote?.md5, remote?.sizeBytes, remote?.backedUpAt)

    /** For a copy seen in the cloud but not compared with a file here: a call with audio on the phone is left alone. */
    @Query(
        """UPDATE recordings SET remote_fileId = :fileId, remote_md5 = :md5, remote_sizeBytes = :sizeBytes,
        remote_backedUpAt = :backedUpAt WHERE id = :id AND localUri IS NULL""",
    )
    suspend fun setRemoteIfNotLocal(id: String, fileId: String, md5: String?, sizeBytes: Long, backedUpAt: Long)

    /** The file here is not the one in the cloud, so it is not backed up. Compares with the copy known at this moment. */
    @Query(
        """UPDATE recordings SET remote_fileId = NULL, remote_md5 = NULL, remote_sizeBytes = NULL, remote_backedUpAt = NULL
        WHERE rowId = :rowId AND (:localSize IS NULL OR remote_sizeBytes != :localSize)""",
    )
    suspend fun clearRemoteUnlessSize(rowId: Long, localSize: Long?)

    @Query(
        """UPDATE recordings SET localUri = :uri, sizeBytes = :sizeBytes, durationMs = :durationMs, modifiedAt = :modifiedAt
        WHERE rowId = :rowId""",
    )
    suspend fun setLocal(rowId: Long, uri: String, sizeBytes: Long, durationMs: Long, modifiedAt: Long)

    @Query("SELECT transcriptStatus FROM recordings WHERE rowId = :rowId")
    suspend fun transcriptStatus(rowId: Long): TranscriptStatus

    /**
     * The file has more in it than was transcribed. The transcript itself stays until there is a new one. One the user
     * corrected by hand is left alone, since a new one would replace their work.
     */
    @Query(
        """UPDATE recordings SET transcriptStatus = 'NONE'
        WHERE rowId = :rowId AND transcriptStatus IN ('DONE', 'NO_SPEECH', 'FAILED')
        AND NOT EXISTS (SELECT 1 FROM turns WHERE recordingId = recordings.id AND original IS NOT NULL)""",
    )
    suspend fun transcribeAgain(rowId: Long)

    @Query("UPDATE recordings SET localUri = NULL WHERE rowId = :rowId")
    suspend fun clearLocal(rowId: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRow(recording: RecordingEntity): Long

    @Insert
    suspend fun insertSearch(search: SearchEntity)

    /** False when the recording was already there; it is then left as it is. */
    @Transaction
    suspend fun insert(recording: RecordingEntity): Boolean {
        val rowId = insertRow(recording)
        if (rowId == -1L) return false
        insertSearch(SearchEntity(rowId, SearchText.indexWho(recording.contactName, recording.number), said = ""))
        return true
    }

    @Query(
        """UPDATE recordings SET contactName = :name, number = :number, partyKey = COALESCE(:number, :name),
        direction = :direction, identified = :identified WHERE rowId = :rowId AND contactPinned = 0""",
    )
    suspend fun setFoundRow(rowId: Long, name: String?, number: String?, direction: Direction, identified: Boolean): Int

    @Query("UPDATE search SET who = :who WHERE rowid = :rowId")
    suspend fun setSearchWho(rowId: Long, who: String)

    /** What automatic matching found. Does nothing to a contact the user chose, even one chosen a moment ago. */
    @Transaction
    suspend fun setFound(rowId: Long, name: String?, number: String?, direction: Direction, identified: Boolean) {
        if (setFoundRow(rowId, name, number, direction, identified) > 0) setSearchWho(rowId, SearchText.indexWho(name, number))
    }

    @Query(
        """UPDATE recordings SET
            foundName = CASE WHEN contactPinned THEN foundName ELSE contactName END,
            foundNumber = CASE WHEN contactPinned THEN foundNumber ELSE number END,
            contactPinned = 1, contactName = :name, number = :number, partyKey = COALESCE(:number, :name)
        WHERE id = :id""",
    )
    suspend fun pinRow(id: String, name: String?, number: String?)

    @Query(
        """UPDATE recordings SET contactPinned = 0, contactName = foundName, number = foundNumber,
            partyKey = COALESCE(foundNumber, foundName), foundName = NULL, foundNumber = NULL,
            identified = identified AND COALESCE(foundNumber, foundName) IS NOT NULL
        WHERE id = :id AND contactPinned""",
    )
    suspend fun unpinRow(id: String)

    @Query(
        """UPDATE recordings SET number = :number, partyKey = COALESCE(:number, contactName), foundNumber = :foundNumber
        WHERE rowId = :rowId AND contactPinned AND number IS :oldNumber AND foundNumber IS :oldFound""",
    )
    suspend fun renewPinnedRow(rowId: Long, oldNumber: String?, number: String?, oldFound: String?, foundNumber: String?): Int

    /** The same numbers in another way of writing. Does nothing when the user has chosen another contact in the meantime. */
    @Transaction
    suspend fun renewPinned(rowId: Long, oldNumber: String?, number: String?, oldFound: String?, foundNumber: String?) {
        if (renewPinnedRow(rowId, oldNumber, number, oldFound, foundNumber) > 0) reindexWho(rowId)
    }

    @Query("SELECT id FROM recordings WHERE rowId = :rowId")
    suspend fun idOf(rowId: Long): String?

    suspend fun reindexWho(rowId: Long) { idOf(rowId)?.let { reindexWho(it) } }

    @Transaction
    suspend fun pin(id: String, name: String?, number: String?) {
        pinRow(id, name, number)
        reindexWho(id)
    }

    @Transaction
    suspend fun unpin(id: String) {
        unpinRow(id)
        reindexWho(id)
    }

    suspend fun reindexWho(id: String) {
        get(id)?.let { setSearchWho(it.rowId, SearchText.indexWho(it.contactName, it.number)) }
    }
}
