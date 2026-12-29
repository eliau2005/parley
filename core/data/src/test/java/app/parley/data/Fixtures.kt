package app.parley.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.parley.core.Direction
import app.parley.core.Engine
import app.parley.core.RecordingsFolder
import app.parley.core.RemoteCopy
import app.parley.core.Settings
import app.parley.core.Speaker
import app.parley.core.Transcript
import app.parley.core.Turn
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.coroutines.CoroutineContext

internal fun context(): Context = ApplicationProvider.getApplicationContext()

internal fun inMemoryDatabase(): LibraryDatabase =
    Room.inMemoryDatabaseBuilder(context(), LibraryDatabase::class.java).build()

internal fun localMs(text: String) = LocalDateTime.parse(text).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

/** The phone as a test sets it up. A null list is one that cannot be read. */
internal class FakePhone : Phone {
    var files: List<PhoneFile>? = emptyList()
    var calls: List<LoggedCall>? = emptyList()
    var contacts: List<ContactNumber>? = emptyList()
    val heads = mutableMapOf<String, ByteArray>()
    var sizeOf: (String) -> Long? = { uri -> files?.find { it.uri == uri }?.sizeBytes }
    var headReads = 0
    var sizeReads = 0
    var callReads = 0

    /** Files by folder, for tests about folders; [files] are in every folder. */
    val folders = mutableMapOf<RecordingsFolder, List<PhoneFile>>()

    /** Runs when Android is asked to look at a folder. */
    var onRefresh: (RecordingsFolder) -> Unit = {}
    override suspend fun refresh(folder: RecordingsFolder) = onRefresh(folder)

    override fun recordings(chosen: Set<RecordingsFolder>, earlier: Set<RecordingsFolder>) = files?.let { everywhere ->
        everywhere.map { it.copy(chosenFolders = chosen) } +
            chosen.flatMap { folder -> folders[folder].orEmpty().map { it.copy(chosenFolders = setOf(folder)) } } +
            earlier.flatMap { folders[it].orEmpty() }.map { it.copy(chosenFolders = emptySet()) }
    }
    override fun size(uri: String) = sizeOf(uri).also { sizeReads++ }
    override fun head(uri: String): ByteArray? = heads[uri].also { headReads++ }
    override fun calls(fromMs: Long, toMs: Long) = calls?.filter { it.atMs in fromMs..toMs }.also { callReads++ }
    override fun contacts() = contacts
    var country: String? = null
    override fun simCountry() = country
}

internal val NOW = localMs("2026-12-20T12:00:00")

internal class Library(io: CoroutineContext) {
    val db = inMemoryDatabase()
    val phone = FakePhone()
    var now = NOW
    var settings = Settings()
    var homeCountry: String? = null
    private val home = object : HomeCountry {
        override suspend fun get() = homeCountry
        override suspend fun set(country: String) { homeCountry = country }
    }
    val recordings = RoomRecordingRepository(db.recordings(), Scanner(db, phone, { settings }, home, { now }, io), home)
    val transcripts = RoomTranscriptRepository(db, home)
    val words = RoomWordRepository(db)

    suspend fun say(id: String, vararg lines: String) = transcripts.save(transcript(id, *lines))
}

internal fun file(name: String, uri: String = "content://media/$name", size: Long = 1_000, modifiedAtMs: Long = 0) =
    PhoneFile(name, uri, durationMs = 5_000, sizeBytes = size, modifiedAtMs = modifiedAtMs)

internal fun call(at: String, direction: Direction, number: String?, name: String? = null) =
    LoggedCall(localMs(at), direction, number, name)

internal fun remote(fileId: String = "drive1") = RemoteCopy(fileId, "abc", 1_000, Instant.ofEpochMilli(5_000))

internal fun transcript(id: String, vararg lines: String) = Transcript(
    recordingId = id,
    turns = lines.mapIndexed { i, text ->
        Turn(i * 1000L, i * 1000L + 900, if (i % 2 == 0) Speaker.ME else Speaker.OTHER, text)
    },
    engine = Engine.ON_DEVICE,
    model = "test",
    createdAt = Instant.ofEpochMilli(1_000),
)

/** The beginning of an Ogg Opus file with these comment fields. */
internal fun opusHead(vararg fields: String): ByteArray = ByteArrayOutputStream().apply {
    fun int(value: Int) = write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array())
    fun chunk(text: String) = text.toByteArray().let { int(it.size); write(it) }
    write("OggS....OpusHead....OggS....OpusTags".toByteArray())
    chunk("encoder")
    int(fields.size)
    fields.forEach(::chunk)
}.toByteArray()
