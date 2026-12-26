package app.parley.core

import java.time.Instant

/** [UNKNOWN]: neither the recorder nor the call log told it. */
enum class Direction { INCOMING, OUTGOING, UNKNOWN }

/** Which app carried the call. [PHONE] is a regular cellular call. */
enum class CallApp(val label: String) {
    PHONE("Phone"), WHATSAPP("WhatsApp"), WHATSAPP_BUSINESS("WhatsApp Business"), TELEGRAM("Telegram"),
    VIBER("Viber"), SIGNAL("Signal"), MESSENGER("Messenger"), MEET("Google Meet"), GOOGLE_VOICE("Google Voice"),
    ZOOM("Zoom"), TEAMS("Microsoft Teams"), OTHER("");
}

/** The copy of a recording in the user's Drive. [md5] and [sizeBytes] are what Drive itself reported. */
data class RemoteCopy(val fileId: String, val md5: String?, val sizeBytes: Long, val backedUpAt: Instant)

/** Where the audio is right now. [MISSING]: on neither side (deleted outside the app); its transcript is kept. */
enum class AudioLocation { PHONE_ONLY, PHONE_AND_CLOUD, CLOUD_ONLY, MISSING }

enum class TranscriptStatus { NONE, QUEUED, RUNNING, DONE, NO_SPEECH, FAILED }

/** One recorded call. [id] is the recorder's own file name, which is unique and never changes. */
data class Recording(
    val id: String,
    val startedAt: Instant,
    val direction: Direction,
    val app: CallApp,
    val contactName: String?,
    /** As people write it locally (05…), or null when unknown or withheld. */
    val number: String?,
    val durationMs: Long,
    val sizeBytes: Long,
    /** content:// URI of the audio on this phone, or null when it is not here. */
    val localUri: String?,
    val remote: RemoteCopy?,
    val transcriptStatus: TranscriptStatus,
    /** The user chose the contact by hand; automatic matching must not change it. */
    val contactPinned: Boolean = false,
) {
    val location: AudioLocation
        get() = when {
            localUri != null && remote != null -> AudioLocation.PHONE_AND_CLOUD
            localUri != null -> AudioLocation.PHONE_ONLY
            remote != null -> AudioLocation.CLOUD_ONLY
            else -> AudioLocation.MISSING
        }

    /** Identifies the other party across calls, for grouping and for their voiceprint. Null when unknown. */
    val partyKey: String? get() = number ?: contactName
}

/**
 * [VOICE_1] and [VOICE_2]: two voices were told apart, but which one is the user is not known yet (VOICE_1 speaks first).
 * [UNKNOWN]: they could not be told apart.
 */
enum class Speaker { ME, OTHER, VOICE_1, VOICE_2, UNKNOWN }

/** [original] is what the engine wrote, when the user has since edited the text; null when untouched. */
data class Turn(
    val startMs: Long, val endMs: Long, val speaker: Speaker, val text: String, val original: String? = null,
)

enum class Engine { ON_DEVICE, GEMINI }

data class Transcript(
    val recordingId: String,
    val turns: List<Turn>,
    val engine: Engine,
    val model: String,
    val createdAt: Instant,
) {
    /** The user corrected it by hand. Nothing automatic may replace it. */
    val edited: Boolean get() = turns.any { it.original != null }
}

/** A recording found by search; [snippet] is the matching transcript text, when that is what matched. */
data class LibraryItem(val recording: Recording, val snippet: String? = null)

enum class LibraryFilter { ALL, INCOMING, OUTGOING, MESSENGERS, TRANSCRIBED, NOT_BACKED_UP, CLOUD_ONLY }

/** Everyone with at least one recorded call. */
data class Party(val key: String, val name: String?, val number: String?, val calls: Int, val lastCallAt: Instant)

data class LibraryStats(
    val recordings: Int, val localBytes: Long, val backedUp: Int, val cloudOnly: Int,
    val transcribed: Int, val notBackedUp: Int, val notTranscribed: Int,
)
