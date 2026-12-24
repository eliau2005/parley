package app.parley.data

import androidx.room.withTransaction
import app.parley.core.LearnedWord
import app.parley.core.Occurrences
import app.parley.core.WordChange
import app.parley.core.WordRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.time.Instant

private const val CALLS_AT_ONCE = 100

internal class RoomWordRepository(private val db: LibraryDatabase) : WordRepository {
    private val dao = db.words()

    override fun words(): Flow<List<LearnedWord>> = dao.observe().map { rows ->
        rows.map { LearnedWord(it.id, it.toChange(), Instant.ofEpochMilli(it.learnedAt), it.timesUsed) }
    }.distinctUntilChanged()

    override suspend fun learn(change: WordChange) {
        val valid = change.validOrNull() ?: return
        dao.put(WordEntity(key = ruleKey(valid.from), fromText = valid.from, toText = valid.to, learnedAt = System.currentTimeMillis()))
    }

    override suspend fun forget(id: Long) = dao.delete(id)

    override suspend fun countExisting(change: WordChange): Occurrences = visit(change) { _, _ -> }

    override suspend fun applyToExisting(change: WordChange): Occurrences {
        val transcripts = db.transcripts()
        return visit(change) { recordingId, changed ->
            transcripts.updateTurns(changed)
            transcripts.reindexSaid(recordingId)
        }
    }

    /** Calls [onCall] with the altered turns of each call. All or nothing: in one transaction, and off the main thread. */
    private suspend fun visit(change: WordChange, onCall: suspend (String, List<TurnEntity>) -> Unit): Occurrences {
        val valid = change.validOrNull() ?: return Occurrences(0, 0)
        val rules = WordRules(listOf(valid))
        // The index has every word with its Hebrew prefixes taken off, so it finds all calls that could be altered.
        val match = SearchText.match(SearchText.words(valid.from))
        var places = 0
        var calls = 0
        return withContext(Dispatchers.Default) {
            db.withTransaction {
                for (ids in dao.callsSaying(match).chunked(CALLS_AT_ONCE)) {
                    for ((recordingId, turns) in dao.turnsOf(ids).filter { it.original == null }.groupBy { it.recordingId }) {
                        val changed = turns.mapNotNull { turn ->
                            val result = rules.apply(turn.text)
                            places += result.places
                            if (result.places > 0) turn.copy(text = result.text) else null
                        }
                        if (changed.isEmpty()) continue
                        calls++
                        onCall(recordingId, changed)
                    }
                }
                Occurrences(places, calls)
            }
        }
    }
}

/** Null for a rule without words, or one that changes nothing but case and punctuation. */
private fun WordChange.validOrNull(): WordChange? {
    val from = ruleKey(from)
    val to = ruleKey(to)
    return if (from.isEmpty() || to.isEmpty() || from == to) null else WordChange(this.from.trim(), this.to.trim())
}
