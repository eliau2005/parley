package app.parley.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
internal interface WordDao {
    @Query("SELECT * FROM words ORDER BY learnedAt DESC, id DESC")
    fun observe(): Flow<List<WordEntity>>

    @Query("SELECT * FROM words")
    suspend fun all(): List<WordEntity>

    /** Replaces the rule with the same key. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(word: WordEntity)

    @Query("DELETE FROM words WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE words SET timesUsed = timesUsed + :times WHERE id = :id")
    suspend fun addUses(id: Long, times: Int)

    /** Transcripts that may have the words of [match] in them. */
    @Query("SELECT id FROM recordings WHERE rowId IN (SELECT rowid FROM search WHERE said MATCH :match)")
    suspend fun callsSaying(match: String): List<String>

    @Query("SELECT * FROM turns WHERE recordingId IN (:recordingIds)")
    suspend fun turnsOf(recordingIds: List<String>): List<TurnEntity>
}
