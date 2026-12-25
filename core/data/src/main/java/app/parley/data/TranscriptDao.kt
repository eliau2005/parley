package app.parley.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import app.parley.core.Speaker
import app.parley.core.TranscriptStatus
import kotlinx.coroutines.flow.Flow

@Dao
internal interface TranscriptDao {
    @Transaction
    @Query("SELECT * FROM transcripts WHERE recordingId = :recordingId")
    fun observe(recordingId: String): Flow<TranscriptWithTurns?>

    @Transaction
    @Query("SELECT * FROM transcripts WHERE recordingId = :recordingId")
    suspend fun get(recordingId: String): TranscriptWithTurns?

    /** Room asks again after every change to the table, and passes on an answer that is the same. */
    @Query("SELECT DISTINCT recordingId FROM turns WHERE TRIM(text) != ''")
    fun withWords(): Flow<List<String>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(transcript: TranscriptEntity)

    @Query("DELETE FROM turns WHERE recordingId = :recordingId")
    suspend fun clearTurns(recordingId: String)

    @Insert
    suspend fun insertTurns(turns: List<TurnEntity>)

    @Query("UPDATE search SET said = :said WHERE rowid = (SELECT rowId FROM recordings WHERE id = :recordingId)")
    suspend fun setSearchSaid(recordingId: String, said: String)

    @Query("UPDATE recordings SET transcriptStatus = :status WHERE id = :recordingId")
    suspend fun setStatus(recordingId: String, status: TranscriptStatus): Int

    @Query("SELECT * FROM turns WHERE recordingId = :recordingId ORDER BY position")
    suspend fun turns(recordingId: String): List<TurnEntity>

    @Update
    suspend fun updateTurns(turns: List<TurnEntity>)

    suspend fun reindexSaid(recordingId: String) = setSearchSaid(recordingId, saidTerms(turns(recordingId)))

    /** An empty transcript does not replace one that has text. */
    @Transaction
    suspend fun save(transcript: TranscriptEntity, turns: List<TurnEntity>) {
        val id = transcript.recordingId
        val hasText = turns.any { it.text.isNotBlank() }
        val keepOld = !hasText && turns(id).any { it.text.isNotBlank() }
        val status = if (hasText || keepOld) TranscriptStatus.DONE else TranscriptStatus.NO_SPEECH
        check(setStatus(id, status) == 1) { "Transcript for a recording that is not in the library" }
        if (keepOld) return
        put(transcript)
        clearTurns(id)
        insertTurns(turns)
        setSearchSaid(id, saidTerms(turns))
    }

    /** Each turn is changed once, from what it was before, so two speakers can trade places. */
    @Transaction
    suspend fun relabel(recordingId: String, change: Map<Speaker, Speaker>) =
        updateTurns(turns(recordingId).mapNotNull { turn -> change[speakerOf(turn.speaker)]?.let { turn.copy(speaker = it.name) } })
}

private fun saidTerms(turns: List<TurnEntity>) = SearchText.index(turns.joinToString("\n") { it.text })
