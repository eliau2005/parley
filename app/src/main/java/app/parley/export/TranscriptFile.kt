package app.parley.export

import app.parley.core.CallApp
import app.parley.core.Direction
import app.parley.core.Engine
import app.parley.core.Recording
import app.parley.core.Speaker
import app.parley.core.Transcript
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.time.DateTimeException
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** One transcript as other apps get it. The format is a promise to them: docs/TRANSCRIPT-FILES.md says what may change. */
class TranscriptFile private constructor(val name: String, val bytes: ByteArray) {
    /** Tells whether the file has to be written again. */
    val digest: String by lazy { MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) } }

    companion object {
        const val MIME = "application/json"

        /** After the whole name of the recording, so that a file with this name can only be one of ours. */
        const val EXTENSION = ".parley.json"

        fun nameOf(recordingId: String) = recordingId + EXTENSION

        fun of(call: Recording, transcript: Transcript) = TranscriptFile(
            nameOf(call.id), JSON.encodeToString(FileJson.serializer(), json(call, transcript)).toByteArray(),
        )
    }
}

@OptIn(ExperimentalSerializationApi::class)
private val JSON = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
    encodeDefaults = true
}

@Serializable
private class FileJson(
    val format: String = "parley-transcript",
    val version: Int = 1,
    val recording: RecordingJson,
    val transcript: TranscriptJson,
)

@Serializable
private class RecordingJson(
    val id: String, val fileName: String, val startedAt: String, val durationMs: Long, val direction: String, val app: String,
    val otherParty: PartyJson,
)

@Serializable
private class PartyJson(val name: String?, val number: String?)

@Serializable
private class TranscriptJson(
    val engine: String, val model: String, val createdAt: String, val edited: Boolean, val segments: List<SegmentJson>,
)

@Serializable
private class SegmentJson(val speaker: String, val startMs: Long, val endMs: Long, val text: String)

private fun json(call: Recording, transcript: Transcript) = FileJson(
    recording = RecordingJson(
        id = call.id,
        fileName = call.id,
        startedAt = DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(call.startedAt.atOffset(offsetOf(call))),
        durationMs = call.durationMs,
        direction = when (call.direction) {
            Direction.INCOMING -> "incoming"
            Direction.OUTGOING -> "outgoing"
            Direction.UNKNOWN -> "unknown"
        },
        app = call.app.word,
        otherParty = PartyJson(call.contactName, call.number),
    ),
    transcript = TranscriptJson(
        engine = when (transcript.engine) {
            Engine.ON_DEVICE -> "on_device"
            Engine.GEMINI -> "gemini"
        },
        model = transcript.model,
        createdAt = transcript.createdAt.toString(),
        edited = transcript.edited,
        segments = transcript.turns.map { SegmentJson(it.speaker.word, it.startMs, it.endMs, it.text) },
    ),
)

// Written out, not taken from the names in the code: renaming something there must not change the files.
private val CallApp.word: String
    get() = when (this) {
        CallApp.PHONE -> "phone"
        CallApp.WHATSAPP -> "whatsapp"
        CallApp.WHATSAPP_BUSINESS -> "whatsapp_business"
        CallApp.TELEGRAM -> "telegram"
        CallApp.VIBER -> "viber"
        CallApp.SIGNAL -> "signal"
        CallApp.MESSENGER -> "messenger"
        CallApp.MEET -> "google_meet"
        CallApp.GOOGLE_VOICE -> "google_voice"
        CallApp.ZOOM -> "zoom"
        CallApp.TEAMS -> "microsoft_teams"
        CallApp.OTHER -> "other"
    }

private val Speaker.word: String
    get() = when (this) {
        Speaker.ME -> "me"
        Speaker.OTHER -> "other"
        Speaker.VOICE_1 -> "voice_1"
        Speaker.VOICE_2 -> "voice_2"
        Speaker.UNKNOWN -> "unknown"
    }

private val NAME_TIME = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")

/**
 * The recorder writes local time into the file's name, so the name says which offset applied. The phone's own time zone
 * would be another one after a flight, and would rewrite every file.
 */
private fun offsetOf(call: Recording): ZoneOffset = try {
    offsetInName(LocalDateTime.parse(call.id.take(15), NAME_TIME), call.startedAt)
} catch (_: DateTimeException) {
    null
} ?: ZoneId.systemDefault().rules.getOffset(call.startedAt)

private fun offsetInName(local: LocalDateTime, at: Instant): ZoneOffset? {
    val seconds = Duration.between(at, local.toInstant(ZoneOffset.UTC)).seconds
    return if (seconds % 900 == 0L) ZoneOffset.ofTotalSeconds(Math.toIntExact(seconds)) else null
}
