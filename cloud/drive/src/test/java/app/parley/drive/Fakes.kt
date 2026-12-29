package app.parley.drive

import android.app.PendingIntent
import android.content.Intent
import app.parley.core.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import okhttp3.OkHttpClient
import java.io.File
import java.io.InputStream
import java.time.Instant

internal val START: Instant = Instant.parse("2026-12-10T09:30:00Z")

internal fun recording(
    id: String = "20261210_113000_in.ogg", local: String? = "content://media/external/audio/media/1", size: Long = 0,
    remote: RemoteCopy? = null, name: String? = "Dana", number: String? = "0521234567", startedAt: Instant = START,
) = Recording(id, startedAt, Direction.INCOMING, CallApp.WHATSAPP, name, number, 58_000, size, local, remote, TranscriptStatus.NONE)

internal class FakeRecordings(vararg initial: Recording) : RecordingRepository {
    val rows = MutableStateFlow(initial.associateBy { it.id })
    var scans = 0
    var onSetRemote: () -> Unit = {}

    fun row(id: String) = rows.value.getValue(id)
    fun put(r: Recording) { rows.value += r.id to r }

    override fun library(query: String, filter: LibraryFilter, partyKey: String?) = rows.map { m -> m.values.map { LibraryItem(it) } }
    override fun parties(): Flow<List<Party>> = emptyFlow()
    override fun stats(): Flow<LibraryStats> = emptyFlow()
    override fun recording(id: String) = rows.map { it[id] }
    override suspend fun get(id: String) = rows.value[id]
    override suspend fun scan() = ScanResult(emptyList(), rows.value.size).also { scans++ }
    override suspend fun pinContact(id: String, name: String?, number: String?) = Unit
    override suspend fun unpinContact(id: String) = Unit
    override suspend fun pendingBackup() = rows.value.values.filter { it.localUri != null && it.remote == null }.sortedBy { it.startedAt }
    override suspend fun setRemote(id: String, remote: RemoteCopy?) { onSetRemote(); put(rows.value.getValue(id).copy(remote = remote)) }
    override suspend fun addFromCloud(recording: Recording) {
        val row = rows.value[recording.id] ?: return put(recording)
        if (row.localUri == null && recording.remote != null) put(row.copy(remote = recording.remote))
    }
    override suspend fun pendingTranscription(): List<Recording> = emptyList()
    override suspend fun setTranscriptStatus(id: String, status: TranscriptStatus) = Unit
    override suspend fun resetInterrupted() = Unit
}

internal class FakeSettings(initial: Settings = Settings(backupEnabled = true)) : SettingsRepository {
    override val settings = MutableStateFlow(initial)
    override suspend fun current() = settings.first()
    override suspend fun update(change: (Settings) -> Settings) { settings.value = change(settings.value) }
}

internal class FakeTranscripts : TranscriptRepository {
    val all = MutableStateFlow(emptyMap<String, Transcript>())

    fun say(id: String, text: String) {
        all.value += id to Transcript(id, listOf(Turn(0, 1000, Speaker.ME, text)), Engine.ON_DEVICE, "model", START)
    }

    override fun transcript(recordingId: String) = all.map { it[recordingId] }
    override suspend fun get(recordingId: String) = all.value[recordingId]
    override fun withWords() = all.map { it.keys.toList() }
    override suspend fun save(transcript: Transcript) { all.value += transcript.recordingId to transcript }
    override suspend fun relabel(recordingId: String, change: Map<Speaker, Speaker>) = Unit
    override suspend fun editTurn(recordingId: String, startMs: Long, expected: String, text: String): List<WordChange>? = null
}

internal class FakeAuthorizer(vararg tokens: String) : Authorizer {
    private val left = ArrayDeque(tokens.toList())
    var asked = 0
    var account: String? = null
    val cleared = mutableListOf<String>()
    var failure: DriveException? = null
    var next: Grant? = null

    override suspend fun authorize(account: String?): Grant {
        this.account = account
        asked++
        failure?.let { throw it }
        return next ?: Grant.Token(if (left.size > 1) left.removeFirst() else left.first())
    }
    override suspend fun fromConsent(result: Intent?): Grant = failure?.let { throw it } ?: Grant.Token(left.first())
    override suspend fun clear(token: String) { cleared += token }
}

internal class FakePhone : PhoneAudio, PhoneRemoval {
    val files = mutableMapOf<String, ByteArray>()
    val names = mutableMapOf<String, String>()
    val gone = mutableSetOf<String>()
    var requested: List<String>? = null
    var onOpen: (String) -> Unit = {}
    lateinit var dialog: PendingIntent

    override fun open(uri: String): InputStream {
        onOpen(uri)
        return files[uri]?.inputStream() ?: throw LocalReadException(null)
    }
    override fun name(uri: String) = names[uri]
    override fun canRequest(uri: String) = uri.startsWith("content://media/")
    override fun deleteRequest(uris: List<String>): PendingIntent { requested = uris; return dialog }
    override fun isGone(uri: String) = uri in gone
}

/** The module's parts around a [FakeDrive]. */
internal class Bench(dir: File, vararg rows: Recording, authorizer: FakeAuthorizer = FakeAuthorizer("token-1")) {
    val drive = FakeDrive()
    val storeFile = File(dir, "drive.json")
    val store = DriveStore(storeFile).also { s -> s.update { it.copy(connected = true, accountEmail = "me@example.com", copiesAccount = "me@example.com") } }
    val recordings = FakeRecordings(*rows)
    val transcripts = FakeTranscripts()
    val settings = FakeSettings()
    val phone = FakePhone()
    val auth = authorizer
    val tokens = TokenSource(authorizer, store)
    var backoffs = 0
    private val noWait: Backoff = { backoffs++ }
    val client = DriveClient(DriveHttp(OkHttpClient(), tokens, noWait), drive.server.url("/"))
    val uploader = Uploader(client, store, phone, noWait)
    val status = BackupStatus(store)
    val reconciler = Reconciler(recordings, client, store)
    val runner = BackupRunner(recordings, settings, client, store, status, uploader, reconciler,
        TranscriptBackup(recordings, transcripts, client, store, status) { call, t -> "${call.contactName}: ${t.turns.single().text}".toByteArray() })

    suspend fun run(reconcile: Boolean = false) = runner.run(reconcile) { false }

    /** A recording on the phone with these bytes; returns the row. */
    fun onPhone(id: String, bytes: ByteArray, n: Int, startedAt: Instant = START, remote: RemoteCopy? = null, name: String? = "Dana"): Recording {
        val uri = "content://media/external/audio/media/$n"
        phone.files[uri] = bytes
        phone.names[uri] = id
        return recording(id, uri, bytes.size.toLong(), remote, startedAt = startedAt, name = name).also(recordings::put)
    }

    /** The same, already backed up. */
    fun backedUp(id: String, bytes: ByteArray, n: Int, startedAt: Instant = START): FakeDrive.Stored {
        val file = drive.add("drive-$n", bytes, RecordingFile.properties(recording(id)))
        onPhone(id, bytes, n, startedAt, RemoteCopy(file.id, file.md5, bytes.size.toLong(), START))
        return file
    }
}

