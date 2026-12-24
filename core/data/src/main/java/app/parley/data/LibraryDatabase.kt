package app.parley.data

import androidx.room.AutoMigration
import androidx.room.ColumnInfo
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation
import androidx.room.RoomDatabase
import app.parley.core.CallApp
import app.parley.core.Direction
import app.parley.core.Engine
import app.parley.core.Recording
import app.parley.core.RemoteCopy
import app.parley.core.Speaker
import app.parley.core.Transcript
import app.parley.core.TranscriptStatus
import app.parley.core.Turn
import app.parley.core.WordChange
import java.time.Instant

@Entity(
    tableName = "recordings",
    indices = [Index("id", unique = true), Index("startedAt"), Index("partyKey", "startedAt")],
)
internal data class RecordingEntity(
    /** Ties the row to its [SearchEntity], which can only have a numeric key. */
    @PrimaryKey(autoGenerate = true) val rowId: Long = 0,
    val id: String,
    val startedAt: Long,
    val direction: Direction,
    val app: CallApp,
    val contactName: String?,
    val number: String?,
    /** [Recording.partyKey], stored so calls can be grouped by it. */
    val partyKey: String?,
    val contactPinned: Boolean = false,
    /** What was found automatically, kept while the user's own choice is shown. */
    val foundName: String? = null,
    val foundNumber: String? = null,
    /** The call log or the file's tags have been read for this call; there is nothing more to learn from them. */
    val identified: Boolean = false,
    val durationMs: Long,
    val sizeBytes: Long,
    val localUri: String?,
    /** When the local file last changed, as of the last scan; 0 when it was never here. */
    val modifiedAt: Long = 0,
    @Embedded(prefix = "remote_") val remote: RemoteEntity?,
    val transcriptStatus: TranscriptStatus = TranscriptStatus.NONE,
)

internal data class RemoteEntity(val fileId: String, val md5: String?, val sizeBytes: Long, val backedUpAt: Long)

@Entity(tableName = "transcripts")
internal data class TranscriptEntity(
    @PrimaryKey val recordingId: String,
    val engine: Engine,
    val model: String,
    val createdAt: Long,
)

@Entity(tableName = "turns", primaryKeys = ["recordingId", "position"])
internal data class TurnEntity(
    val recordingId: String,
    val position: Int,
    val startMs: Long,
    val endMs: Long,
    /** A [Speaker] by name; read with [speakerOf]. */
    val speaker: String,
    val text: String,
    /** The text before the user edited it; null when they did not. */
    val original: String? = null,
)

/** A rule the user taught: always write [toText] for [fromText]. */
@Entity(tableName = "words", indices = [Index("key", unique = true)])
internal data class WordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** [fromText] as [ruleKey] has it, so one expression has one rule however it is written. */
    val key: String,
    val fromText: String,
    val toText: String,
    val learnedAt: Long,
    val timesUsed: Int = 0,
)

/** Terms made by [SearchText], not readable text. One row per recording, so words may match in either column. */
@Fts4
@Entity(tableName = "search")
internal data class SearchEntity(
    @PrimaryKey @ColumnInfo(name = "rowid") val rowId: Long,
    val who: String,
    val said: String,
)

internal data class TranscriptWithTurns(
    @Embedded val transcript: TranscriptEntity,
    @Relation(parentColumn = "recordingId", entityColumn = "recordingId") val turns: List<TurnEntity>,
)

@Database(
    entities = [RecordingEntity::class, TranscriptEntity::class, TurnEntity::class, SearchEntity::class, WordEntity::class],
    version = 2,
    // 2: turns.original and the words table. Transcripts cannot be made again once the audio is gone, so a new version
    // always comes with a migration, and never falls back to an empty database.
    autoMigrations = [AutoMigration(from = 1, to = 2)],
)
internal abstract class LibraryDatabase : RoomDatabase() {
    abstract fun recordings(): RecordingDao
    abstract fun transcripts(): TranscriptDao
    abstract fun words(): WordDao
}

internal fun RecordingEntity.toModel() = Recording(
    id = id,
    startedAt = Instant.ofEpochMilli(startedAt),
    direction = direction,
    app = app,
    contactName = contactName,
    number = number,
    durationMs = durationMs,
    sizeBytes = sizeBytes,
    localUri = localUri,
    remote = remote?.run { RemoteCopy(fileId, md5, sizeBytes, Instant.ofEpochMilli(backedUpAt)) },
    transcriptStatus = transcriptStatus,
    contactPinned = contactPinned,
)

internal fun RemoteCopy.toEntity() = RemoteEntity(fileId, md5, sizeBytes, backedUpAt.toEpochMilli())

internal fun WordEntity.toChange() = WordChange(fromText, toText)

internal fun speakerOf(stored: String): Speaker = Speaker.entries.find { it.name == stored } ?: Speaker.UNKNOWN

internal fun TranscriptWithTurns.toModel() = Transcript(
    recordingId = transcript.recordingId,
    turns = turns.sortedBy { it.position }.map { Turn(it.startMs, it.endMs, speakerOf(it.speaker), it.text, it.original) },
    engine = transcript.engine,
    model = transcript.model,
    createdAt = Instant.ofEpochMilli(transcript.createdAt),
)
