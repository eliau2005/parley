package app.parley.drive

import app.parley.core.AudioFormats
import app.parley.core.CallApp
import app.parley.core.Direction
import app.parley.core.Recording
import app.parley.core.RemoteCopy
import app.parley.core.TranscriptStatus
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/** How a recording is written to Drive (name, description, private properties) and read back. */
internal object RecordingFile {
    const val ID = "parley_id"
    const val TYPE = "parley_type"
    const val TYPE_RECORDING = "recording"
    const val TYPE_TRANSCRIPT = "transcript"
    /** Not [ID], so that no search for a recording, by any version of Parley, finds its transcript. */
    private const val TRANSCRIPT_OF = "parley_transcript_of"
    private const val TRANSCRIPT_MIME = "application/json"
    private const val START = "parley_start"
    private const val DIRECTION = "parley_dir"
    private const val APP = "parley_app"
    private const val DURATION = "parley_ms"
    private const val NAME = "parley_name"
    private const val NUMBER = "parley_number"

    /** Drive's limit for one property, key and value together, in UTF-8 bytes. */
    private const val PROPERTY_BYTES = 124
    /** Drive allows 30 private properties; an id is a file name (255 bytes), and no name needs more than this. */
    private const val MAX_PIECES = 4

    fun of(r: Recording, folderId: String, zone: ZoneId = ZoneId.systemDefault()) = NewFile(
        name = fileName(r, zone),
        mimeType = AudioFormats.typeOf(r.id),
        parents = listOf(folderId),
        description = description(r, zone),
        appProperties = properties(r),
    )

    fun properties(r: Recording): Map<String, String> = buildMap {
        put(TYPE, TYPE_RECORDING)
        putText(ID, r.id)
        put(START, r.startedAt.toEpochMilli().toString())
        put(DIRECTION, when (r.direction) { Direction.INCOMING -> "in"; Direction.OUTGOING -> "out"; Direction.UNKNOWN -> "unknown" })
        put(APP, r.app.name)
        put(DURATION, r.durationMs.toString())
        r.contactName?.let { putText(NAME, it) }
        r.number?.let { putText(NUMBER, it) }
    }

    /** The transcript of [r], next to its recording and named after it. The format is in docs/TRANSCRIPT-FILES.md. */
    fun ofTranscript(r: Recording, folderId: String, zone: ZoneId = ZoneId.systemDefault()) = NewFile(
        name = fileName(r, zone) + ".parley.json",
        mimeType = TRANSCRIPT_MIME,
        parents = listOf(folderId),
        appProperties = buildMap {
            put(TYPE, TYPE_TRANSCRIPT)
            putText(TRANSCRIPT_OF, r.id)
        },
    )

    fun transcriptOf(file: DriveFile): String? = file.appProperties.text(TRANSCRIPT_OF)

    /** Finds the files of one recording. A long id is cut here, so the caller must still compare [recordingId]. */
    fun queryFor(id: String) = "${DriveClient.hasProperty(ID, pieces(ID, id).first())} and trashed=false"

    fun recordingId(file: DriveFile): String? = file.appProperties.text(ID)

    /** The catalogue row for a call known only from Drive, or null when what it needs is not there. */
    fun toRecording(file: DriveFile): Recording? {
        val props = file.appProperties
        return Recording(
            id = recordingId(file) ?: return null,
            startedAt = props[START]?.toLongOrNull()?.let(Instant::ofEpochMilli) ?: return null,
            direction = when (props[DIRECTION]) { "in" -> Direction.INCOMING; "out" -> Direction.OUTGOING; "unknown" -> Direction.UNKNOWN; else -> return null },
            app = CallApp.entries.firstOrNull { it.name == props[APP] } ?: CallApp.OTHER,
            contactName = props.text(NAME),
            number = props.text(NUMBER),
            durationMs = props[DURATION]?.toLongOrNull() ?: 0,
            sizeBytes = file.size ?: return null,
            localUri = null,
            remote = toRemoteCopy(file) ?: return null,
            transcriptStatus = TranscriptStatus.NONE,
        )
    }

    fun toRemoteCopy(file: DriveFile): RemoteCopy? = file.size?.let { RemoteCopy(file.id, file.md5Checksum, it, createdAt(file)) }

    fun createdAt(file: DriveFile): Instant = try {
        file.createdTime?.let(Instant::parse) ?: Instant.EPOCH
    } catch (_: DateTimeParseException) {
        Instant.EPOCH
    }

    /** Sorts by date in any file list: `2026-12-17 15-28-34 · WhatsApp outgoing · Dana · 0521234567 · 00-58.ogg` */
    fun fileName(r: Recording, zone: ZoneId): String {
        val parts = listOfNotNull(
            FILE_TIME.format(r.startedAt.atZone(zone)),
            kind(r),
            r.contactName?.take(80),
            r.number,
            "Unknown".takeIf { r.partyKey == null },
            minutes(r.durationMs, "-").takeIf { r.durationMs > 0 },
        )
        return clean(parts.joinToString(" · ")) + "." + AudioFormats.endingOf(r.id)
    }

    /** One folder per number, so two people of the same name stay apart. */
    fun folderName(r: Recording): String =
        clean(listOfNotNull(r.contactName, r.number).joinToString(" · ")).ifEmpty { "Unknown" }

    private fun description(r: Recording, zone: ZoneId) = listOfNotNull(
        "Call: ${kind(r)}",
        r.contactName?.let { "Contact: $it" },
        r.number?.let { "Number: $it" },
        "Started: ${READ_TIME.format(r.startedAt.atZone(zone))}",
        if (r.durationMs > 0) "Length: ${minutes(r.durationMs, ":")}" else null,
        "Original file: ${r.id}",
    ).joinToString("\n")

    private fun kind(r: Recording): String {
        val direction = when (r.direction) {
            Direction.INCOMING -> "incoming"
            Direction.OUTGOING -> "outgoing"
            Direction.UNKNOWN -> "call"
        }
        return if (r.app == CallApp.PHONE) direction else "${r.app.label} $direction".trim()
    }

    private fun minutes(ms: Long, separator: String): String {
        val s = ms / 1000
        val parts = if (s >= 3600) listOf(s / 3600, s % 3600 / 60, s % 60) else listOf(s / 60, s % 60)
        return parts.joinToString(separator) { "%02d".format(Locale.ROOT, it) }
    }

    private fun clean(s: String) = s.replace(Regex("""[/\\\p{Cntrl}]"""), "-").trim()

    // Long text goes over several properties (key, key_2, key_3…) and not in the description, which the user may edit.
    private fun MutableMap<String, String>.putText(key: String, text: String) =
        pieces(key, text).take(MAX_PIECES).forEachIndexed { i, piece -> put(pieceKey(key, i), piece) }

    private fun Map<String, String>.text(key: String): String? =
        generateSequence(0) { it + 1 }.map { this[pieceKey(key, it)] }.takeWhile { it != null }.joinToString("").ifEmpty { null }

    private fun pieceKey(key: String, i: Int) = if (i == 0) key else "${key}_${i + 1}"

    private fun pieces(key: String, text: String): List<String> {
        val room = PROPERTY_BYTES - key.length - 2 // "_2"
        val pieces = mutableListOf(StringBuilder())
        var used = 0
        text.codePoints().forEach { c ->
            val letter = String(Character.toChars(c))
            val bytes = letter.toByteArray().size
            if (used + bytes > room) { pieces += StringBuilder(); used = 0 }
            pieces.last().append(letter)
            used += bytes
        }
        return pieces.map(StringBuilder::toString)
    }

    private val FILE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm-ss", Locale.ROOT)
    private val READ_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
}
