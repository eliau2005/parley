package app.parley.core

import android.app.PendingIntent
import android.content.Intent
import android.content.IntentSender
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.time.Duration
import java.time.Instant

// ---------------------------------------------------------------- backup (:cloud:drive)

enum class BackupProblem { NEEDS_SIGN_IN, NO_NETWORK, DRIVE_FULL, NOT_CONFIGURED, OTHER }

/** The transcripts in Drive that this phone does not know, at the last look. */
data class RestoreState(
    val running: Boolean = false,
    /** Files read so far, out of [total]. */
    val done: Int = 0,
    val total: Int = 0,
    /** Transcripts that are now on the phone. */
    val restored: Int = 0,
    /** Files that cannot be read, and files that need a newer Parley. They stay in Drive as they are. */
    val damaged: Int = 0,
    val tooNew: Int = 0,
    /** All of them were looked at. False after a failure or a stop: then the next run goes on. */
    val complete: Boolean = false,
)

data class BackupState(
    val connected: Boolean = false,
    val accountEmail: String? = null,
    val running: Boolean = false,
    /** Recording id -> 0..100, for uploads of audio in progress. */
    val uploads: Map<String, Int> = emptyMap(),
    /** Files of this run, transcripts included. */
    val done: Int = 0,
    val total: Int = 0,
    val lastSuccessAt: Instant? = null,
    val problem: BackupProblem? = null,
    /** Null until Drive has been looked at, in this run of the app. */
    val restore: RestoreState? = null,
)

sealed interface ConnectStep {
    data object Connected : ConnectStep
    /** Launch this, then pass the result intent to [BackupController.finishConnect]. */
    data class NeedsConsent(val intentSender: IntentSender) : ConnectStep
    data class Failed(val problem: BackupProblem, val detail: String?) : ConnectStep
}

interface BackupController {
    val state: StateFlow<BackupState>
    suspend fun connect(): ConnectStep
    suspend fun finishConnect(result: Intent?): ConnectStep
    /** Forgets the account on this phone. Files stay in Drive. */
    suspend fun disconnect()
    /** Starts now. Safe to call while running. */
    fun backUpNow()
    /** Applies the current settings to the background schedule (starts or cancels it). */
    suspend fun reschedule()
    /** Starts a run after each change to a transcript, while transcripts are backed up. Never returns. */
    suspend fun watchTranscripts()
    /** Opens the backup folder in Drive, or null before the first backup. */
    suspend fun folderIntent(): Intent?
    /**
     * Re-reads what is in Drive, so a copy the user deleted there stops counting as a backup, and calls of another phone or
     * from before a reinstall join the library: recordings, and transcripts with or without one. What is cut short is
     * finished by the next backup run. Sends nothing.
     */
    suspend fun reconcile(): Result<Unit>
}

// ---------------------------------------------------------------- free up space (:cloud:drive)

/** Why a recording's local file may not be removed. [NOT_CHECKED]: no network or sign-in, so nothing is known. */
enum class KeepReason { NOT_BACKED_UP, MISSING_IN_DRIVE, CONTENT_DIFFERS, TOO_RECENT, UNREADABLE, NOT_CHECKED }

data class FreeUpPlan(
    /** Every one of these was checked in Drive a moment ago: present, not trashed, same size and MD5 as the phone's file. */
    val removable: List<Recording>,
    val kept: Map<KeepReason, Int>,
) {
    val bytes: Long get() = removable.sumOf { it.sizeBytes }
}

data class VerifyProgress(val checked: Int, val total: Int, val plan: FreeUpPlan?)

/**
 * Removes local audio that is safely in Drive. SAFETY RULE: this is the only code in Parley that can delete a file from
 * the phone. It runs only from the Free up space screen, after the user pressed the button, and Android shows its own
 * confirmation on top. No worker, schedule, setting or notification may call it.
 */
interface SpaceManager {
    /** Checks each candidate against Drive live. Emits progress; the last emission has the plan. */
    fun verify(olderThanDays: Int): Flow<VerifyProgress>
    /** Android's own delete dialog for exactly [plan]'s files. */
    fun deleteRequest(plan: FreeUpPlan): PendingIntent
    /** After the dialog: looks at what is really gone and updates the catalogue. Returns the bytes freed. */
    suspend fun confirmRemoved(plan: FreeUpPlan): Long
}

// ---------------------------------------------------------------- audio access

/** Reads a recording's audio wherever it is. Implemented in :cloud:drive. */
interface AudioAccess {
    /** A URI for the player: the local content URI, or [REMOTE_SCHEME]://<fileId> streamed from Drive. Null if missing. */
    fun playbackUri(recording: Recording): String?
    /**
     * A file descriptor-friendly URI for decoding: the local content URI, or a file:// copy downloaded to the cache.
     * Call [releaseTemp] when finished.
     */
    suspend fun openForDecoding(recording: Recording): String
    fun releaseTemp(uri: String)

    companion object { const val REMOTE_SCHEME = "parley-drive" }
}

// ---------------------------------------------------------------- transcription (:speech)

sealed interface ModelState {
    data object Missing : ModelState
    data class Downloading(val bytes: Long, val total: Long) : ModelState
    data class Failed(val detail: String?) : ModelState
    data object Ready : ModelState
}

/** With [TranscribeWhen.AFTER_CALL], older calls than this wait for charging. */
val NewCallAge: Duration = Duration.ofDays(1)

enum class TranscriptionPhase { PREPARING, LISTENING, IDENTIFYING, ASKING_GEMINI, SAVING }

data class TranscriptionJob(val recordingId: String, val phase: TranscriptionPhase, val percent: Int)

/** What queued calls are waiting for, when nothing is running. */
enum class WaitingFor { MODEL, NETWORK, CHARGING, GEMINI_QUOTA, SIGN_IN, STORAGE }

/** Why the last attempt at a call gave nothing new. Its earlier transcript, if any, is untouched. */
enum class TranscriptionFailure { GEMINI_QUOTA, GEMINI_KEY, GEMINI_MODEL, GEMINI_OTHER, AUDIO, OTHER }

/** [queued] does not count [current]. [failures] is by recording id, for this run of the app. */
data class TranscriptionState(
    val current: TranscriptionJob? = null,
    val queued: Int = 0,
    val waitingFor: WaitingFor? = null,
    val failures: Map<String, TranscriptionFailure> = emptyMap(),
)

data class VoiceprintInfo(val ownerLearned: Boolean, val ownerSamples: Int, val contacts: Int)

/** [id] is what Google's API calls it, [name] what Google calls it for people. */
data class GeminiModel(val id: String, val name: String)

data class GeminiModels(
    /** Those that Google lists for the user's key and that can transcribe calls. Being listed is no promise that the key may use one. */
    val listed: List<GeminiModel> = emptyList(),
    /** Chosen by the user, but refused by Google or answered by another model. Not asked again until the user chooses again. */
    val refused: Set<String> = emptySet(),
)

enum class GeminiKeyCheck { VALID, INVALID, NO_NETWORK }

interface TranscriptionController {
    val state: StateFlow<TranscriptionState>
    val models: StateFlow<ModelState>
    /** Of the files that [Settings.callLanguages] need, how much is here already. */
    val modelBytesOnPhone: StateFlow<Long>

    /** Resumable and checksum-verified. */
    fun downloadModels(allowMetered: Boolean)
    fun cancelModelDownload()
    suspend fun deleteModels()
    /**
     * Call after changing [Settings.callLanguages]. Deletes the models that no chosen language needs, and stops a download that
     * was for others. What is missing now is for [downloadModels].
     */
    suspend fun languagesChanged()

    /**
     * Asked for by hand: runs now, whatever the schedule says. [engine] null means the default for the settings. [language]: the
     * user says that all of this call is in this one of their languages.
     */
    fun transcribe(recordingId: String, engine: Engine? = null, language: String? = null)
    /** Every recording without a transcript. */
    fun transcribeAllMissing()
    fun cancelAll()
    /** Applies the current settings to the background schedule. */
    suspend fun reschedule()
    /**
     * Queues and schedules whatever the library says still needs a transcript, as the settings allow. Reads the library
     * itself, so nothing is lost when an earlier call was cut short. Cheap: call it after every scan and reconcile.
     */
    suspend fun queueWaiting()

    fun voiceprints(): Flow<VoiceprintInfo>
    suspend fun forgetVoiceprints()
    /**
     * The user says the sides of this call are reversed: exchanges them in the transcript and corrects what was learned
     * from it. Both happen or neither does, whatever becomes of the screen that asked.
     */
    fun swapSpeakers(recordingId: String)
    /**
     * The user says which of the two voices is theirs ([me] is VOICE_1 or VOICE_2). The transcript is relabelled and the
     * voice learned, so someone with only regular calls can teach Parley their voice too.
     */
    fun identifyMe(recordingId: String, me: Speaker)

    val geminiKeySet: StateFlow<Boolean>
    /**
     * Checks [key] with Google and stores it only if it is valid and the caller was not cancelled meanwhile. Encrypted with
     * a key that never leaves Android Keystore. Never logged.
     */
    suspend fun setGeminiKey(key: String): GeminiKeyCheck
    suspend fun clearGeminiKey()

    /** Kept from the last time Google was asked, so also there when offline. */
    val geminiModels: StateFlow<GeminiModels>
    /** Asks Google for the list again, at most once a day. Sends the key and nothing else. False when it could not be had. */
    suspend fun refreshGeminiModels(): Boolean
    /** The user is choosing a model, perhaps the same one again: what was refused before may be tried once more. */
    suspend fun forgetGeminiRefusals()
}
