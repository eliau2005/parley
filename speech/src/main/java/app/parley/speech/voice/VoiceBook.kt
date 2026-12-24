package app.parley.speech.voice

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import app.parley.core.RecordingRepository
import app.parley.core.VoiceprintInfo
import app.parley.speech.SpeechDb
import app.parley.speech.list
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update

/** What one call told us about its two voices. */
internal data class CallVoices(
    val recordingId: String,
    /** From separate channels, where the sides are known for certain. */
    val separate: Boolean,
    /** The user or, while not [named], the voice that spoke first. */
    val first: FloatArray?,
    val second: FloatArray?,
    /** False while nobody has said which of the two is the user. */
    val named: Boolean,
    /** Good enough to count towards voiceprints. */
    val learned: Boolean,
    /** The user told us who is who. */
    val confirmed: Boolean = false,
    /** The user turned round the sides we had found. */
    val swapped: Boolean = false,
    /** What a second swap brings back. */
    val learnedBefore: Boolean = false,
    val confirmedBefore: Boolean = false,
)

/**
 * The voices learned on this phone. What each call contributed is kept apart and voiceprints are worked out from that when
 * needed, so a call can be corrected or forgotten without a trace. Whose voice a call's other side is, is looked up in the
 * library each time, because the user can still give the call another contact.
 */
internal class VoiceBook(private val db: SpeechDb, private val recordings: RecordingRepository) {
    private val changes = MutableStateFlow(0)

    val info: Flow<VoiceprintInfo> = combine(changes, recordings.library()) { _, library ->
        val owner = ownerPrint(ownerSamples())
        val parties = library.associate { it.recording.id to it.recording.partyKey }
        VoiceprintInfo(owner != null, owner?.samples ?: 0, callsWithContact().mapNotNull { parties[it] }.distinct().size)
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    /** The user's voiceprint, or null until it is known. */
    fun owner(): FloatArray? = ownerPrint(ownerSamples())?.vector

    suspend fun contact(partyKey: String?): FloatArray? {
        if (partyKey == null) return null
        val calls = recordings.library(partyKey = partyKey).first().mapTo(HashSet()) { it.recording.id }
        return contactPrint(callsWithContact().filter { it in calls }.take(CONTACT_CALLS).mapNotNull { get(it)?.second }.reversed())
    }

    /** Newest first. */
    private fun callsWithContact(): List<String> = db.readableDatabase
        .rawQuery("SELECT recording FROM voices WHERE learned = 1 AND named = 1 AND second IS NOT NULL ORDER BY seq DESC", null)
        .list { it.getString(0) }

    fun get(recordingId: String): CallVoices? =
        db.readableDatabase.query("voices", null, "recording = ?", arrayOf(recordingId), null, null, null).list(::row).firstOrNull()

    fun save(voices: CallVoices) {
        db.writableDatabase.insertWithOnConflict("voices", null, voices.values(), SQLiteDatabase.CONFLICT_REPLACE)
        changes.update { it + 1 }
    }

    fun forget(recordingId: String) {
        if (db.writableDatabase.delete("voices", "recording = ?", arrayOf(recordingId)) > 0) changes.update { it + 1 }
    }

    fun forgetAll() {
        db.writableDatabase.delete("voices", null, null)
        changes.update { it + 1 }
    }

    /**
     * The user says the sides of this call are the wrong way round, which makes the corrected sides certain. Swapping again
     * brings back what was there. A call that taught us no voices is noted all the same, for when it is transcribed again.
     */
    fun swap(recordingId: String) {
        val old = get(recordingId) ?: CallVoices(recordingId, separate = false, null, null, named = true, learned = false)
        if (!old.named) return
        val turned = old.copy(first = old.second, second = old.first, swapped = !old.swapped)
        save(
            if (old.swapped) turned.copy(learned = old.learnedBefore, confirmed = old.confirmedBefore)
            else turned.copy(learned = true, confirmed = true, learnedBefore = old.learned, confirmedBefore = old.confirmed),
        )
    }

    /** The user says which of the two unnamed voices is theirs. */
    fun identify(recordingId: String, firstIsMe: Boolean) {
        val old = get(recordingId)?.takeIf { !it.named } ?: return
        save(old.named(firstIsMe).copy(confirmed = true))
    }

    /** Calls whose two voices are still waiting for a name. */
    fun unnamed(): List<CallVoices> =
        db.readableDatabase.query("voices", null, "named = 0", null, null, null, "seq").list(::row)

    private fun ownerSamples(): List<OwnerSample> = listOf("separate = 1", "separate = 0").flatMap { kind ->
        db.readableDatabase
            .query("voices", null, "learned = 1 AND named = 1 AND first IS NOT NULL AND $kind", null, null, null, "seq DESC", "$OWNER_CALLS")
            .list(::row).reversed().map { OwnerSample(it.first!!, it.separate || it.confirmed) }
    }

    private fun row(c: Cursor): CallVoices {
        fun flag(name: String) = c.getInt(c.getColumnIndexOrThrow(name)) == 1
        fun voice(name: String) = c.getBlob(c.getColumnIndexOrThrow(name))?.let { unpack(it).single() }
        return CallVoices(
            c.getString(c.getColumnIndexOrThrow("recording")), flag("separate"), voice("first"), voice("second"), flag("named"),
            flag("learned"), flag("confirmed"), flag("swapped"), flag("learned_before"), flag("confirmed_before"),
        )
    }

    private fun CallVoices.values() = ContentValues().apply {
        put("recording", recordingId)
        put("first", first?.let { pack(listOf(it)) })
        put("second", second?.let { pack(listOf(it)) })
        for ((name, flag) in listOf(
            "separate" to separate, "named" to named, "learned" to learned, "confirmed" to confirmed, "swapped" to swapped,
            "learned_before" to learnedBefore, "confirmed_before" to confirmedBefore,
        )) put(name, if (flag) 1 else 0)
    }

    private companion object {
        const val OWNER_CALLS = 40
        const val CONTACT_CALLS = 12
    }
}

/** The same call once it is known whose its voices are. */
internal fun CallVoices.named(firstIsMe: Boolean) =
    copy(first = if (firstIsMe) first else second, second = if (firstIsMe) second else first, named = true, learned = true)
