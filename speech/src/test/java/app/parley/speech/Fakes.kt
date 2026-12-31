package app.parley.speech

import app.parley.core.AudioAccess
import app.parley.core.CallApp
import app.parley.core.CallLanguages
import app.parley.core.Direction
import app.parley.core.Engine
import app.parley.core.LibraryFilter
import app.parley.core.LibraryItem
import app.parley.core.LibraryStats
import app.parley.core.Party
import app.parley.core.Recording
import app.parley.core.RecordingRepository
import app.parley.core.RecordingsFolder
import app.parley.core.RemoteCopy
import app.parley.core.ScanResult
import app.parley.core.Settings
import app.parley.core.SettingsRepository
import app.parley.core.Speaker
import app.parley.core.SpeechModelInfo
import app.parley.core.Transcript
import app.parley.core.TranscriptRepository
import app.parley.core.TranscriptStatus
import app.parley.core.Turn
import app.parley.core.WordChange
import app.parley.speech.recognition.SpeechRecognizer
import app.parley.speech.recognition.StretchRecognizer
import app.parley.speech.voice.VoiceEmbedder
import app.parley.speech.work.NetworkStatus
import app.parley.speech.work.SpeechEngines
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.io.IOException
import java.time.Instant

val NOW: Instant = Instant.parse("2026-01-10T20:00:00Z")

fun recording(id: String, startedAt: Instant = NOW, number: String? = "050", local: Boolean = true) = Recording(
    id, startedAt, Direction.INCOMING, CallApp.PHONE, null, number, 60_000, 1000, if (local) "content://$id" else null,
    if (local) null else RemoteCopy("drive-$id", null, 1000, NOW), TranscriptStatus.NONE,
)

fun transcript(id: String, vararg speakers: Speaker, engine: Engine = Engine.ON_DEVICE) =
    Transcript(id, speakers.mapIndexed { i, s -> Turn(i * 1000L, i * 1000L + 900, s, "t$i") }, engine, "m", NOW)

/** The catalogue and the transcripts, with the status changes that the real ones make. */
class FakeLibrary(vararg initial: Recording) : RecordingRepository {
    val rows = MutableStateFlow(initial.associateBy { it.id })
    val transcripts = MutableStateFlow(emptyMap<String, Transcript>())
    /** So many of the next status changes fail. */
    var statusFailures = 0
    var savesFail = false

    fun status(id: String) = rows.value.getValue(id).transcriptStatus

    override fun library(query: String, filter: LibraryFilter, partyKey: String?): Flow<List<LibraryItem>> =
        rows.map { all -> all.values.filter { partyKey == null || it.partyKey == partyKey }.map { LibraryItem(it) } }
    override fun parties(): Flow<List<Party>> = error("unused")
    override fun stats(): Flow<LibraryStats> = error("unused")
    override fun recording(id: String) = rows.map { it[id] }
    override suspend fun get(id: String): Recording? = rows.value[id]
    override suspend fun scan(about: RecordingsFolder?): ScanResult = error("unused")
    override suspend fun pinContact(id: String, name: String?, number: String?) = error("unused")
    override suspend fun unpinContact(id: String) = error("unused")
    override suspend fun pendingBackup(): List<Recording> = error("unused")
    override suspend fun setRemote(id: String, remote: RemoteCopy?) = error("unused")
    override suspend fun addFromCloud(recording: Recording) = error("unused")
    override suspend fun pendingTranscription() = rows.value.values
        .filter { it.transcriptStatus in setOf(TranscriptStatus.NONE, TranscriptStatus.QUEUED) }.sortedByDescending { it.startedAt }

    override suspend fun setTranscriptStatus(id: String, status: TranscriptStatus) {
        if (statusFailures > 0) { statusFailures--; throw IOException("private") }
        rows.update { all -> all + (id to (all[id] ?: return@update all).copy(transcriptStatus = status)) }
    }

    override suspend fun resetInterrupted() {
        rows.value.values.filter { it.transcriptStatus == TranscriptStatus.RUNNING }.forEach { setTranscriptStatus(it.id, TranscriptStatus.QUEUED) }
    }

    val asTranscripts = object : TranscriptRepository {
        override fun transcript(recordingId: String) = transcripts.map { it[recordingId] }
        override suspend fun get(recordingId: String) = transcripts.value[recordingId]
        override fun withWords() = transcripts.map { all -> all.values.filter { it.turns.isNotEmpty() }.map { it.recordingId } }
        override suspend fun save(transcript: Transcript, mayReplace: (Transcript?) -> Boolean): Boolean {
            if (savesFail) throw IOException("private")
            if (!mayReplace(transcripts.value[transcript.recordingId])) return false
            transcripts.update { it + (transcript.recordingId to transcript) }
            setTranscriptStatus(transcript.recordingId, if (transcript.turns.isEmpty()) TranscriptStatus.NO_SPEECH else TranscriptStatus.DONE)
            return true
        }
        override suspend fun restore(call: Recording, transcript: Transcript, replacing: Transcript?): Boolean {
            if (transcripts.value[call.id] != replacing) return false
            rows.update { mapOf(call.id to call) + it }
            transcripts.update { it + (call.id to transcript) }
            setTranscriptStatus(call.id, TranscriptStatus.DONE)
            return true
        }
        /** Like the real one, but without looking for words to learn. */
        override suspend fun editTurn(recordingId: String, startMs: Long, expected: String, text: String): List<WordChange>? {
            val old = transcripts.value[recordingId] ?: return null
            val turns = old.turns.map {
                if (it.startMs != startMs || it.text != expected) it
                else it.copy(text = text, original = (it.original ?: it.text).takeIf { engine -> engine != text })
            }
            transcripts.update { it + (recordingId to old.copy(turns = turns)) }
            return emptyList()
        }
        override suspend fun relabel(recordingId: String, change: Map<Speaker, Speaker>) = transcripts.update { all ->
            val old = all[recordingId] ?: return@update all
            all + (recordingId to old.copy(turns = old.turns.map { it.copy(speaker = change[it.speaker] ?: it.speaker) }))
        }
    }
}

class FakeSettings(initial: Settings = Settings(callLanguages = setOf("he"))) : SettingsRepository {
    override val settings = MutableStateFlow(initial)
    var beforeRead: suspend () -> Unit = {}
    override suspend fun current(): Settings {
        beforeRead()
        return settings.first()
    }
    override suspend fun update(change: (Settings) -> Settings) = settings.update(change)
}

class FakeAudio : AudioAccess {
    val open = mutableListOf<String>()
    var failure: IOException? = null
    var scheme = "content"
    override fun playbackUri(recording: Recording) = recording.localUri
    override suspend fun openForDecoding(recording: Recording): String {
        failure?.let { throw it }
        return "$scheme://${recording.id}".also { open += it }
    }
    override fun releaseTemp(uri: String) { open -= uri }
}

internal class FakeNetwork(override var online: Boolean = true, override var unmetered: Boolean = true) : NetworkStatus

internal class FakeEngines(
    var ready: Boolean = true, private val recognizer: SpeechRecognizer? = null, private val embedder: VoiceEmbedder? = null,
    private val stretches: StretchRecognizer? = null, var languages: Set<String> = setOf("he", "en"),
) : SpeechEngines {
    var releases = 0
    override suspend fun ready(languages: Set<String>) = ready && this.languages.containsAll(languages)
    override val present get() = ready
    override fun models(languages: Set<String>) = CallLanguages.models(languages)
    override fun streaming(model: SpeechModelInfo) = recognizer ?: error("no recogniser")
    override fun stretches(model: SpeechModelInfo) = stretches ?: error("no recogniser of stretches")
    override fun embedder() = embedder ?: error("no embedder")
    override fun release() { releases++ }
}
