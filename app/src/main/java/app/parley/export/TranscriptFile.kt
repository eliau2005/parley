package app.parley.export

import app.parley.core.CallApp
import app.parley.core.Direction
import app.parley.core.Engine
import app.parley.core.ReadTranscript
import app.parley.core.Recording
import app.parley.core.Speaker
import app.parley.core.Transcript
import app.parley.core.TranscriptFormat
import app.parley.core.TranscriptStatus
import app.parley.core.Turn
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.charset.CharacterCodingException
import java.security.MessageDigest
import java.time.DateTimeException
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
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

    /** For the backup, which also has to get everything back from the file. */
    object Format : TranscriptFormat {
        override fun write(call: Recording, transcript: Transcript) = of(call, transcript).bytes

        override fun read(bytes: ByteArray): ReadTranscript = try {
            val text = bytes.decodeToString(throwOnInvalidSequence = true)
            // Before the rest, which a higher version may have in another way.
            val head = JSON.decodeFromString(HeadJson.serializer(), text)
            when {
                head.format != FORMAT || head.version < 1 -> ReadTranscript.Damaged
                head.version > VERSION -> ReadTranscript.TooNew
                else -> JSON.decodeFromString(FileJson.serializer(), text).read()
            }
        } catch (_: CharacterCodingException) {
            ReadTranscript.Damaged
        } catch (_: IllegalArgumentException) { // SerializationException is one of these.
            ReadTranscript.Damaged
        } catch (_: DateTimeException) {
            ReadTranscript.Damaged
        } catch (_: ArithmeticException) { // A time that does not fit in milliseconds.
            ReadTranscript.Damaged
        }
    }
}

private const val FORMAT = "parley-transcript"
private const val VERSION = 1

@OptIn(ExperimentalSerializationApi::class)
private val JSON = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
    encodeDefaults = true
    ignoreUnknownKeys = true
}

@Serializable
private class HeadJson(val format: String, val version: Int)

@Serializable
private class FileJson(
    val format: String = FORMAT,
    val version: Int = VERSION,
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

@OptIn(ExperimentalSerializationApi::class)
@Serializable
private class SegmentJson(
    val speaker: String, val startMs: Long, val endMs: Long, val text: String,
    /** Only in a corrected line, so that files without corrections stay as they were before there was such a field. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val original: String? = null,
)

private fun json(call: Recording, transcript: Transcript) = FileJson(
    recording = RecordingJson(
        id = call.id,
        fileName = call.id,
        startedAt = DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(call.startedAt.atOffset(offsetOf(call))),
        durationMs = call.durationMs,
        direction = call.direction.word,
        app = call.app.word,
        otherParty = PartyJson(call.contactName, call.number),
    ),
    transcript = TranscriptJson(
        engine = transcript.engine.word,
        model = transcript.model,
        createdAt = transcript.createdAt.toString(),
        edited = transcript.edited,
        segments = transcript.turns.map { SegmentJson(it.speaker.word, it.startMs, it.endMs, it.text, it.original) },
    ),
)

/** An app or a speaker that is not known here reads as such. An engine cannot: saying the wrong one is about where the audio went. */
private fun FileJson.read(): ReadTranscript {
    val engine = Engine.entries.find { it.word == transcript.engine } ?: return ReadTranscript.TooNew
    val lines = transcript.segments
    require(recording.id.isNotBlank() && recording.durationMs >= 0)
    require(lines.any { it.text.isNotBlank() } && lines.all { it.startMs >= 0 && it.endMs >= 0 })
    // Written before the files said which lines were corrected. Taking all for corrected keeps them safe from being replaced.
    val someAreCorrected = transcript.edited && lines.none { it.original != null }
    return ReadTranscript.Whole(
        Recording(
            id = recording.id,
            startedAt = OffsetDateTime.parse(recording.startedAt).toInstant().inMillis(),
            direction = Direction.entries.find { it.word == recording.direction } ?: Direction.UNKNOWN,
            app = CallApp.entries.find { it.word == recording.app } ?: CallApp.OTHER,
            contactName = recording.otherParty.name,
            number = recording.otherParty.number,
            durationMs = recording.durationMs,
            sizeBytes = 0,
            localUri = null,
            remote = null,
            transcriptStatus = TranscriptStatus.NONE,
        ),
        Transcript(
            recording.id,
            lines.map { line ->
                Turn(line.startMs, line.endMs, Speaker.entries.find { it.word == line.speaker } ?: Speaker.UNKNOWN, line.text,
                    line.original ?: line.text.takeIf { someAreCorrected })
            },
            engine, transcript.model, Instant.parse(transcript.createdAt).inMillis(),
        ),
    )
}

/** As the library keeps times. */
private fun Instant.inMillis() = Instant.ofEpochMilli(toEpochMilli())

// Written out, not taken from the names in the code: renaming something there must not change the files.
private val Direction.word: String
    get() = when (this) {
        Direction.INCOMING -> "incoming"
        Direction.OUTGOING -> "outgoing"
        Direction.UNKNOWN -> "unknown"
    }

private val Engine.word: String
    get() = when (this) {
        Engine.ON_DEVICE -> "on_device"
        Engine.GEMINI -> "gemini"
    }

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
