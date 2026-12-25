package app.parley.speech.work

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import app.parley.core.Engine
import app.parley.core.TranscriptStatus
import app.parley.speech.SpeechDb
import app.parley.speech.list
import java.time.Instant

/** In the order in which they are served. */
internal enum class Priority { BY_HAND, NEW_CALL, BULK }

/**
 * [seq] is null for a recording that nobody asked for: it was picked from the backlog. [before] is the status the recording
 * had before, and has again if nothing comes of this.
 */
internal class Request(
    val seq: Long?, val recordingId: String, val engine: Engine?, val priority: Priority, val before: TranscriptStatus,
    /** The user agreed that Gemini gets this call although its audio has to come from Drive. */
    val fromDrive: Boolean = false,
    /** The user says that all of this call is in this language. Null leaves it to the settings. */
    val language: String? = null,
) {
    val explicit get() = seq != null && priority != Priority.NEW_CALL
    /** Is there a transcript that this would only replace? One of a recording that has grown since does not count. */
    val replaces get() = before == TranscriptStatus.DONE || before == TranscriptStatus.NO_SPEECH
}

/** What is waiting to be transcribed, and how often each recording was tried. Survives the process. */
internal class RequestQueue(private val db: SpeechDb) {

    /**
     * A new request replaces an earlier one for the same recording. Asking by hand starts the count of attempts anew.
     * [status] is what the library says now, [edits] are the user's corrections that this request may replace, and
     * [fromDrive] is their consent to send Gemini this call from Drive. [language]: the only one in this call.
     */
    fun add(
        recordingId: String, engine: Engine?, priority: Priority, status: TranscriptStatus, edits: String? = null, fromDrive: Boolean = false,
        language: String? = null,
    ) {
        if (priority != Priority.NEW_CALL) clearAttempts(recordingId)
        val old = all().firstOrNull { it.recordingId == recordingId }
        // Pressing twice is one request, also when the first is already being served.
        if (old != null && old.engine == engine && old.language == language && old.priority <= priority) {
            // Asked by hand again, now knowing of later corrections.
            if (priority == Priority.BY_HAND) {
                set(recordingId, ContentValues().apply { put("edits", edits); put("from_drive", if (old.fromDrive || fromDrive) 1 else 0) })
            }
            return
        }
        val before = old?.before ?: status.takeIf { it != TranscriptStatus.QUEUED && it != TranscriptStatus.RUNNING } ?: TranscriptStatus.NONE
        val values = ContentValues().apply {
            put("recording", recordingId)
            put("engine", engine?.name)
            put("priority", priority.ordinal)
            put("before", before.name)
            put("edits", edits)
            put("from_drive", if (fromDrive) 1 else 0)
            put("language", language)
        }
        db.writableDatabase.insertWithOnConflict("requests", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun all(): List<Request> = db.readableDatabase
        .rawQuery("SELECT seq, recording, engine, priority, before, from_drive, language FROM requests ORDER BY priority, seq", null)
        .list {
            Request(
                it.getLong(0), it.getString(1), it.getString(2)?.let(Engine::valueOf), Priority.entries[it.getInt(3)],
                TranscriptStatus.valueOf(it.getString(4)), it.getInt(5) == 1, it.getString(6),
            )
        }

    fun contains(recordingId: String) = all().any { it.recordingId == recordingId }

    fun size() = all().size

    /** Only this very request: the user may have asked again meanwhile, for the other engine. */
    fun remove(request: Request) {
        request.seq?.let { db.writableDatabase.delete("requests", "seq = ?", arrayOf(it.toString())) }
    }

    /** The recording has been transcribed and is [status] now. A request that stays must not harm that. */
    fun onSaved(recordingId: String, status: TranscriptStatus) =
        set(recordingId, ContentValues().apply { put("before", status.name); putNull("edits") })

    /** The corrections that a request for this recording may replace, or null for none. */
    fun replaceableEdits(recordingId: String): String? = db.readableDatabase
        .rawQuery("SELECT edits FROM requests WHERE recording = ?", arrayOf(recordingId)).list { it.getString(0) }.firstOrNull()

    private fun set(recordingId: String, values: ContentValues) {
        db.writableDatabase.update("requests", values, "recording = ?", arrayOf(recordingId))
    }

    fun clear() { db.writableDatabase.delete("requests", null, null) }

    fun attempts(recordingId: String): Int = db.readableDatabase
        .rawQuery("SELECT count FROM attempts WHERE recording = ?", arrayOf(recordingId)).list { it.getInt(0) }.firstOrNull() ?: 0

    fun setAttempts(recordingId: String, count: Int) {
        val values = ContentValues().apply { put("recording", recordingId); put("count", count) }
        db.writableDatabase.insertWithOnConflict("attempts", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun clearAttempts(recordingId: String) {
        db.writableDatabase.delete("attempts", "recording = ?", arrayOf(recordingId))
    }

    /** When the user last cancelled everything. What was there by then does not start by itself soon after. */
    var cancelledAt: Instant?
        get() = db.readableDatabase.rawQuery("SELECT at FROM cancelled", null).list { Instant.ofEpochMilli(it.getLong(0)) }.firstOrNull()
        set(value) {
            db.writableDatabase.delete("cancelled", null, null)
            if (value != null) db.writableDatabase.insert("cancelled", null, ContentValues().apply { put("at", value.toEpochMilli()) })
        }
}
