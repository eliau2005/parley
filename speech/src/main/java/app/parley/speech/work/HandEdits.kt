package app.parley.speech.work

import app.parley.core.Transcript
import app.parley.core.TranscriptRepository
import java.util.concurrent.ConcurrentHashMap

/** Tells one state of the user's own corrections from another, or null when there are none. Who speaks is not part of it. */
internal fun Transcript?.edits(): String? = this?.turns?.filter { it.original != null }?.ifEmpty { null }
    ?.joinToString("\u0000") { "${it.startMs} ${it.text}" }?.let { sha256(it.toByteArray()) }

/** Was it made at another time? Correcting a transcript or naming its speakers leaves it the same one. */
internal fun Transcript?.isAnotherThan(other: Transcript?): Boolean = this?.createdAt != other?.createdAt || this?.engine != other?.engine

/** Which calls the user has corrected by hand. Nothing automatic may replace those. */
internal class HandEdits(private val transcripts: TranscriptRepository) {
    /** Where there is no transcript there is nothing to correct, and looking again at each of a long backlog would be slow. */
    private val withoutTranscript: MutableSet<String> = ConcurrentHashMap.newKeySet()

    suspend fun has(recordingId: String): Boolean {
        if (recordingId in withoutTranscript) return false
        val transcript = transcripts.get(recordingId)
        if (transcript == null) withoutTranscript += recordingId
        return transcript?.edited == true
    }

    /** Looked up afresh, for the moment when it matters. */
    suspend fun now(recordingId: String): String? = transcripts.get(recordingId).edits()

    fun onSaved(recordingId: String) { withoutTranscript -= recordingId }
}
