package app.parley.core

import kotlinx.coroutines.flow.Flow
import java.time.Instant

/**
 * [total] is how many calls are in the folders Parley reads now, or in the one that was asked about. [unfinished]: a call is
 * still being written, so it has to be looked at again soon. [unknown] is how many audio files are there whose names are not
 * those of a call.
 */
data class ScanResult(val added: List<String>, val total: Int, val unfinished: Boolean = false, val unknown: Int = 0)

/**
 * The catalogue of calls: the single source of truth for every screen and worker. A row is never dropped because
 * its audio left the phone. Implemented in :core:data.
 */
interface RecordingRepository {
    /** Newest first. [query] matches names, numbers and transcript text. */
    fun library(query: String = "", filter: LibraryFilter = LibraryFilter.ALL, partyKey: String? = null): Flow<List<LibraryItem>>
    fun parties(): Flow<List<Party>>
    fun stats(): Flow<LibraryStats>
    fun recording(id: String): Flow<Recording?>
    suspend fun get(id: String): Recording?

    /**
     * Reads the phone's recordings, call log and contacts into the catalogue. Read-only for the phone's files. Always looks in
     * all folders; [about] is the one whose files the answer counts, or null for all of them.
     */
    suspend fun scan(about: RecordingsFolder? = null): ScanResult

    suspend fun pinContact(id: String, name: String?, number: String?)
    suspend fun unpinContact(id: String)

    /** Recordings with audio on the phone and no copy in the cloud, oldest first. */
    suspend fun pendingBackup(): List<Recording>
    suspend fun setRemote(id: String, remote: RemoteCopy?)
    /**
     * Adds a call that is in the cloud but not in the library. For one already here, sets its remote copy only when it
     * has no audio on this phone: a call with local audio gets its remote copy only through [setRemote], from the
     * uploader, after comparing MD5. Otherwise a different file in Drive would count as this one's backup.
     */
    suspend fun addFromCloud(recording: Recording)

    /** Recordings with audio somewhere and transcript status NONE or QUEUED, newest first. */
    suspend fun pendingTranscription(): List<Recording>
    suspend fun setTranscriptStatus(id: String, status: TranscriptStatus)
    /** RUNNING rows left by a process that died go back to QUEUED. */
    suspend fun resetInterrupted()
}

interface TranscriptRepository {
    fun transcript(recordingId: String): Flow<Transcript?>
    suspend fun get(recordingId: String): Transcript?
    /**
     * The calls whose transcript has words in it. Emits at first and again after every change to any transcript, also when
     * the list itself is the same.
     */
    fun withWords(): Flow<List<String>>
    /**
     * Replaces any earlier transcript, updates the search index and marks the recording DONE (or NO_SPEECH when empty).
     * An empty transcript never replaces one that has text: the old one stays and the recording is DONE.
     * [mayReplace] sees the present transcript in the same step as the change; when it says no, nothing is changed and the
     * answer is false.
     */
    suspend fun save(transcript: Transcript, mayReplace: (Transcript?) -> Boolean = { true }): Boolean
    /**
     * Puts back a transcript made earlier, word for word: corrections stay corrections, and learned words are not applied to it
     * again. [call] is added in the same step when the library does not have it, so that nothing can find it without its
     * transcript. Changes nothing and returns false when the present transcript is not [replacing] any more.
     */
    suspend fun restore(call: Recording, transcript: Transcript, replacing: Transcript?): Boolean
    /** Renames speakers in one step; those not in [change] stay. Swapping is {ME: OTHER, OTHER: ME}. */
    suspend fun relabel(recordingId: String, change: Map<Speaker, Speaker>)

    /**
     * Sets the text of the turn starting at [startMs] that now reads [expected]; does nothing and returns null if there is
     * no such turn any more. Keeps the engine's text in [Turn.original]; writing that text back makes the turn untouched
     * again. Returns the word changes worth offering to learn (often none, for example when a sentence was rewritten).
     */
    suspend fun editTurn(recordingId: String, startMs: Long, expected: String, text: String): List<WordChange>?
}

/** One or more whole words that the user replaced: "גמל" by "גב״ל". */
data class WordChange(val from: String, val to: String)

data class LearnedWord(val id: Long, val change: WordChange, val learnedAt: Instant, val timesUsed: Int)

/**
 * Words the user said to always correct. Applied to every transcript as it is saved, whatever engine made it. Learned only
 * when the user says so, never guessed: a wrongly heard word may be a right one elsewhere. Stays on this phone.
 */
interface WordRepository {
    fun words(): Flow<List<LearnedWord>>
    /** Replaces an earlier rule for the same [WordChange.from]. */
    suspend fun learn(change: WordChange)
    suspend fun forget(id: Long)
    /** How many places in how many calls already transcribed [change] would alter. Turns edited by hand are left out. */
    suspend fun countExisting(change: WordChange): Occurrences
    /** Alters them. They do not count as edited by hand. */
    suspend fun applyToExisting(change: WordChange): Occurrences
}

data class Occurrences(val places: Int, val calls: Int)

enum class AppLanguage(val tag: String?) { SYSTEM(null), ENGLISH("en"), HEBREW("iw"), GERMAN("de") }
enum class ThemeMode { SYSTEM, LIGHT, DARK }
/** What the backup to Drive puts there. */
enum class BackupContent(val recordings: Boolean, val transcripts: Boolean) {
    RECORDINGS(true, false), TRANSCRIPTS(false, true), BOTH(true, true)
}
enum class TranscribeWhen { AFTER_CALL, WHILE_CHARGING, MANUAL }

/**
 * A folder on the phone's storage, such as `Recordings/JemRec`; the top of the storage is an empty [path]. [volume] is
 * MediaStore's name for the storage it is on, or null for a folder of that path on any of them.
 * The folders inside it belong to it.
 */
data class RecordingsFolder(val path: String, val volume: String? = null) {
    companion object {
        /** Where JemRec saves unless its user chose otherwise. */
        val DEFAULT = RecordingsFolder("Recordings/JemRec")
    }
}

enum class CallLength { ANY, AT_LEAST, AT_MOST }

/** Which calls Gemini transcribes without being asked. A call has to pass both conditions; the others stay on the phone. */
data class GeminiRule(
    /** [Recording.partyKey] of the people whose calls it gets. Null: everyone, also when it is not known who it was. */
    val people: Set<String>? = null,
    val length: CallLength = CallLength.ANY,
    /** What [length] is about. */
    val minutes: Int = 5,
) {
    val everything: Boolean get() = people == null && length == CallLength.ANY

    fun fits(recording: Recording): Boolean = (people == null || recording.partyKey in people) && when (length) {
        CallLength.ANY -> true
        CallLength.AT_LEAST -> recording.durationMs >= minutes * 60_000L
        // A call whose length is not known is not a short one.
        CallLength.AT_MOST -> recording.durationMs in 1..minutes * 60_000L
    }
}

data class Settings(
    val onboardingDone: Boolean = false,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = false,
    /** Off until the user turns it on; recommended in onboarding and settings. */
    val backupEnabled: Boolean = false,
    val backupOnMeteredNetwork: Boolean = false,
    /** Transcripts go to Drive only once the user asks for it. */
    val backupContent: BackupContent = BackupContent.RECORDINGS,
    /** Applies to new calls. Older recordings always wait for charging, unless asked for by hand. */
    val transcribeWhen: TranscribeWhen = TranscribeWhen.AFTER_CALL,
    /** Learn voices on this phone to tell who is speaking. Voiceprints never leave the phone. */
    val voiceRecognition: Boolean = true,
    /** Codes of [CallLanguages] the user speaks on the phone. Empty until they were asked. */
    val callLanguages: Set<String> = emptySet(),
    /**
     * Does Gemini transcribe calls by itself, those of [geminiRule]? Sends their audio to Google; off by default. Without it a
     * stored key serves only the calls that the user sends one by one.
     */
    val geminiEnabled: Boolean = false,
    val geminiRule: GeminiRule = GeminiRule(),
    /**
     * May Gemini also get calls whose audio is only in Drive? Off by default and asked separately, because Google's rules
     * on data that comes from Drive are stricter, and a free Gemini key lets Google train on what it is sent.
     */
    val geminiFromDrive: Boolean = false,
    /** The one Gemini model to use, or null for Parley's own choice among those it was tested with. */
    val geminiModel: String? = null,
    /** Ask GitHub for a newer Parley, when Parley opens and once a day, and say so when there is one. */
    val checkForUpdates: Boolean = true,
    /** The folder, as a content:// tree URI, where every transcript is also kept as a JSON file. Null: off, as it is at first. */
    val exportFolder: String? = null,
    /** Where new calls are looked for, one for each recorder; never empty. Change them with [readingFrom] and [notReadingFrom]. */
    val recordingsFolders: Set<RecordingsFolder> = setOf(RecordingsFolder.DEFAULT),
    /** Read before. Nothing new is taken from them, but calls already in the library still have their audio there. */
    val earlierFolders: Set<RecordingsFolder> = emptySet(),
) {
    val backsUpRecordings: Boolean get() = backupEnabled && backupContent.recordings
    val backsUpTranscripts: Boolean get() = backupEnabled && backupContent.transcripts

    /** Gemini gets only what it is sent by hand. What was agreed about calls in Drive ends too, and is asked again next time. */
    fun withoutAutomaticGemini() = copy(geminiEnabled = false, geminiFromDrive = false)

    /** Also from [folder], or from it in place of [instead]. */
    fun readingFrom(folder: RecordingsFolder, instead: RecordingsFolder? = null) =
        withFolders(recordingsFolders - setOfNotNull(instead) + folder)

    /** The last folder stays: without any, no call would ever be found. */
    fun notReadingFrom(folder: RecordingsFolder) =
        if (recordingsFolders == setOf(folder)) this else withFolders(recordingsFolders - folder)

    private fun withFolders(folders: Set<RecordingsFolder>) =
        copy(recordingsFolders = folders, earlierFolders = earlierFolders + recordingsFolders - folders)
}

interface SettingsRepository {
    val settings: Flow<Settings>
    suspend fun current(): Settings
    suspend fun update(change: (Settings) -> Settings)
}
