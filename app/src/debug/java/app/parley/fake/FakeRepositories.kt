package app.parley.fake

import app.parley.core.AudioLocation
import app.parley.core.CallApp
import app.parley.core.Direction
import app.parley.core.LearnedWord
import app.parley.core.LibraryFilter
import app.parley.core.LibraryItem
import app.parley.core.LibraryStats
import app.parley.core.Occurrences
import app.parley.core.Party
import app.parley.core.Recording
import app.parley.core.RecordingRepository
import app.parley.core.RecordingsFolder
import app.parley.core.RemoteCopy
import app.parley.core.ScanResult
import app.parley.core.Settings
import app.parley.core.SettingsRepository
import app.parley.core.Speaker
import app.parley.core.Transcript
import app.parley.core.TranscriptRepository
import app.parley.core.TranscriptStatus
import app.parley.core.WordChange
import app.parley.core.WordRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.time.Instant

class FakeSettings(initial: Settings) : SettingsRepository {
    override val settings = MutableStateFlow(initial)
    override suspend fun current() = settings.value
    override suspend fun update(change: (Settings) -> Settings) = settings.update(change)
}

class FakeTranscripts(calls: List<Recording>, language: String) : TranscriptRepository {
    val all = MutableStateFlow(
        calls.filter { it.transcriptStatus == TranscriptStatus.DONE }.associate { it.id to SampleData.transcript(it.id, language) },
    )

    override fun transcript(recordingId: String) = all.map { it[recordingId] }
    override suspend fun get(recordingId: String) = all.value[recordingId]
    override fun withWords() = all.map { saved -> saved.values.filter { t -> t.turns.any { it.text.isNotBlank() } }.map { it.recordingId } }
    override suspend fun save(transcript: Transcript, mayReplace: (Transcript?) -> Boolean): Boolean {
        if (!mayReplace(all.value[transcript.recordingId])) return false
        all.update { it + (transcript.recordingId to transcript) }
        return true
    }
    override suspend fun restore(call: Recording, transcript: Transcript, replacing: Transcript?) = save(transcript) { it == replacing }

    override suspend fun editTurn(recordingId: String, startMs: Long, expected: String, text: String): List<WordChange>? {
        val turn = all.value[recordingId]?.turns?.find { it.startMs == startMs && it.text == expected } ?: return null
        val engines = turn.original ?: turn.text
        val edited = turn.copy(text = text, original = engines.takeIf { it != text })
        all.update { saved ->
            val transcript = saved.getValue(recordingId)
            saved + (recordingId to transcript.copy(turns = transcript.turns.map { if (it.startMs == startMs) edited else it }))
        }
        val before = expected.split(' ')
        val after = text.split(' ')
        // Enough for a fake: the same number of words, some of them different.
        return if (before.size != after.size) emptyList()
        else before.zip(after).filter { (a, b) -> a != b }.map { (a, b) -> WordChange(a.trim(*PUNCTUATION), b.trim(*PUNCTUATION)) }
    }

    override suspend fun relabel(recordingId: String, change: Map<Speaker, Speaker>) = relabelNow(recordingId, change)

    fun relabelNow(recordingId: String, change: Map<Speaker, Speaker>) = all.update { saved ->
        val transcript = saved[recordingId] ?: return@update saved
        saved + (recordingId to transcript.copy(turns = transcript.turns.map { it.copy(speaker = change[it.speaker] ?: it.speaker) }))
    }
}

private val PUNCTUATION = charArrayOf('.', ',', '?', '!')

class FakeWords : WordRepository {
    val all = MutableStateFlow(emptyList<LearnedWord>())
    /** What [countExisting] finds; the real one reads the library. */
    var existing = Occurrences(0, 0)
    val applied = mutableListOf<WordChange>()

    override fun words() = all
    override suspend fun learn(change: WordChange) = all.update { words ->
        words.filter { it.change.from != change.from } + LearnedWord((words.maxOfOrNull { it.id } ?: 0) + 1, change, Instant.now(), 0)
    }
    override suspend fun forget(id: Long) = all.update { words -> words.filter { it.id != id } }
    override suspend fun countExisting(change: WordChange) = existing
    override suspend fun applyToExisting(change: WordChange): Occurrences {
        applied += change
        return existing
    }
}

class FakeRecordings(initial: List<Recording>, private val transcripts: FakeTranscripts) : RecordingRepository {
    val all = MutableStateFlow(initial)
    /** What the next scan will find. */
    var found = emptyList<Recording>()
    var scans = 0
    /** Is a call still being written? */
    var unfinished = false

    override fun library(query: String, filter: LibraryFilter, partyKey: String?): Flow<List<LibraryItem>> =
        combine(all, transcripts.all) { calls, texts ->
            calls.filter { (partyKey == null || it.partyKey == partyKey) && it.passes(filter) }.mapNotNull { call ->
                val who = listOfNotNull(call.contactName, call.number).any { it.contains(query, ignoreCase = true) }
                val said = texts[call.id]?.turns?.firstOrNull { it.text.contains(query, ignoreCase = true) }?.text
                when {
                    query.isEmpty() || who -> LibraryItem(call)
                    said != null -> LibraryItem(call, said)
                    else -> null
                }
            }
        }

    private fun Recording.passes(filter: LibraryFilter) = when (filter) {
        LibraryFilter.ALL -> true
        LibraryFilter.INCOMING -> direction == Direction.INCOMING
        LibraryFilter.OUTGOING -> direction == Direction.OUTGOING
        LibraryFilter.MESSENGERS -> app != CallApp.PHONE
        LibraryFilter.TRANSCRIBED -> transcriptStatus == TranscriptStatus.DONE
        LibraryFilter.NOT_BACKED_UP -> location == AudioLocation.PHONE_ONLY
        LibraryFilter.CLOUD_ONLY -> location == AudioLocation.CLOUD_ONLY
    }

    override fun parties() = all.map { calls ->
        calls.filter { it.partyKey != null }.groupBy { it.partyKey!! }
            .map { (key, own) -> Party(key, own[0].contactName, own[0].number, own.size, own.maxOf { it.startedAt }) }
    }

    override fun stats() = all.map { calls ->
        LibraryStats(
            calls.size, calls.filter { it.localUri != null }.sumOf { it.sizeBytes }, calls.count { it.remote != null },
            calls.count { it.location == AudioLocation.CLOUD_ONLY }, calls.count { it.transcriptStatus == TranscriptStatus.DONE },
            calls.count { it.location == AudioLocation.PHONE_ONLY }, calls.count { it.needsTranscript() },
        )
    }

    override fun recording(id: String) = all.map { calls -> calls.find { it.id == id } }
    override suspend fun get(id: String) = all.value.find { it.id == id }

    override suspend fun scan(about: RecordingsFolder?): ScanResult {
        scans++
        val added = found.also { found = emptyList() }
        all.update { added + it }
        return ScanResult(added.map { it.id }, all.value.count { it.localUri != null }, unfinished)
    }

    fun change(id: String, change: (Recording) -> Recording) =
        all.update { calls -> calls.map { if (it.id == id) change(it) else it } }

    override suspend fun pinContact(id: String, name: String?, number: String?) =
        change(id) { it.copy(contactName = name, number = number, contactPinned = true) }
    override suspend fun unpinContact(id: String) = change(id) { it.copy(contactPinned = false) }
    override suspend fun pendingBackup() = all.value.filter { it.location == AudioLocation.PHONE_ONLY }
    override suspend fun setRemote(id: String, remote: RemoteCopy?) = change(id) { it.copy(remote = remote) }
    override suspend fun addFromCloud(recording: Recording) = all.update { it + recording }
    override suspend fun pendingTranscription() = all.value.filter { it.needsTranscript() }
    override suspend fun setTranscriptStatus(id: String, status: TranscriptStatus) = change(id) { it.copy(transcriptStatus = status) }
    override suspend fun resetInterrupted() = Unit

    private fun Recording.needsTranscript() = location != AudioLocation.MISSING &&
        (transcriptStatus == TranscriptStatus.NONE || transcriptStatus == TranscriptStatus.QUEUED)
}
