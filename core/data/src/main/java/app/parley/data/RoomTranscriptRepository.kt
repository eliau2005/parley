package app.parley.data

import androidx.room.withTransaction
import app.parley.core.Speaker
import app.parley.core.Transcript
import app.parley.core.TranscriptRepository
import app.parley.core.WordChange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

internal class RoomTranscriptRepository(private val db: LibraryDatabase) : TranscriptRepository {
    private val dao = db.transcripts()

    override fun transcript(recordingId: String): Flow<Transcript?> =
        dao.observe(recordingId).map { it?.toModel() }.distinctUntilChanged()

    override suspend fun get(recordingId: String): Transcript? = dao.get(recordingId)?.toModel()

    override fun withWords(): Flow<List<String>> = dao.withWords()

    override suspend fun save(transcript: Transcript) = withContext(Dispatchers.Default) {
        val id = transcript.recordingId
        db.withTransaction {
            val words = db.words().all()
            val rules = WordRules(words.map { it.toChange() })
            val uses = IntArray(words.size)
            val turns = transcript.turns.mapIndexed { i, t ->
                val corrected = rules.apply(t.text)
                corrected.uses.forEachIndexed { word, times -> uses[word] += times }
                TurnEntity(id, i, t.startMs, t.endMs, t.speaker.name, corrected.text)
            }
            dao.save(TranscriptEntity(id, transcript.engine, transcript.model, transcript.createdAt.toEpochMilli()), turns)
            words.forEachIndexed { i, word -> if (uses[i] > 0) db.words().addUses(word.id, uses[i]) }
        }
    }

    override suspend fun relabel(recordingId: String, change: Map<Speaker, Speaker>) = dao.relabel(recordingId, change)

    override suspend fun editTurn(recordingId: String, startMs: Long, expected: String, text: String): List<WordChange>? {
        val written = text.trim()
        if (written.isEmpty()) return null
        return withContext(Dispatchers.Default) {
            val before = db.withTransaction {
                val turn = dao.turns(recordingId).find { it.startMs == startMs && it.text == expected }
                    ?: return@withTransaction null
                val engineText = turn.original ?: turn.text
                val isUntouched = written == engineText.trim()
                dao.updateTurns(
                    listOf(turn.copy(text = if (isUntouched) engineText else written, original = engineText.takeUnless { isUntouched })),
                )
                dao.reindexSaid(recordingId)
                // Going back to the engine's text takes a correction away; it teaches nothing.
                if (isUntouched) written else turn.text
            }
            before?.let { learnableChanges(it, written) }
        }
    }
}
