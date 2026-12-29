package app.parley.fake

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import app.parley.core.AudioAccess
import app.parley.core.BackupController
import app.parley.core.BackupState
import app.parley.core.ConnectStep
import app.parley.core.Engine
import app.parley.core.FreeUpPlan
import app.parley.core.GeminiKeyCheck
import app.parley.core.GeminiModels
import app.parley.core.InstallStep
import app.parley.core.KeepReason
import app.parley.core.ModelState
import app.parley.core.Recording
import app.parley.core.SpaceManager
import app.parley.core.Speaker
import app.parley.core.TranscriptionController
import app.parley.core.TranscriptionState
import app.parley.core.UpdateController
import app.parley.core.UpdateState
import app.parley.core.VerifyProgress
import app.parley.core.VoiceprintInfo
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update

class FakeBackup : BackupController {
    override val state = MutableStateFlow(
        BackupState(connected = true, accountEmail = "sample@example.com", lastSuccessAt = Instant.now().minusSeconds(7_200)),
    )
    var connectResult: ConnectStep = ConnectStep.Connected
    var runs = 0
    var reconciled = 0

    override suspend fun connect() = connectResult.also { step ->
        if (step == ConnectStep.Connected) state.update { it.copy(connected = true, problem = null) }
    }
    override suspend fun finishConnect(result: Intent?) = connect()
    override suspend fun disconnect() { state.value = BackupState() }
    override fun backUpNow() { runs++ }
    override suspend fun reschedule() = Unit
    override suspend fun watchTranscripts() = Unit
    override suspend fun folderIntent(): Intent? = null
    override suspend fun reconcile(): Result<Unit> {
        reconciled++
        return Result.success(Unit)
    }
}

/** As strict as the real one: a delete request exists only for the latest verified plan. */
class FakeSpace(private val context: Context, private val recordings: FakeRecordings) : SpaceManager {
    var plan: FreeUpPlan? = null
    var failure: Exception? = null
    var removes = true
    val verified = mutableListOf<Int>()
    val requested = mutableListOf<FreeUpPlan>()
    val confirmed = mutableListOf<FreeUpPlan>()
    private var approved: FreeUpPlan? = null

    override fun verify(olderThanDays: Int) = flow {
        verified += olderThanDays
        approved = null
        val local = recordings.all.value.filter { it.localUri != null }
        emit(VerifyProgress(0, local.size, null))
        failure?.let { throw it }
        val (safe, unsafe) = local.partition { it.remote != null }
        val result = plan ?: FreeUpPlan(safe, if (unsafe.isEmpty()) emptyMap() else mapOf(KeepReason.NOT_BACKED_UP to unsafe.size))
        approved = result
        emit(VerifyProgress(local.size, local.size, result))
    }

    override fun deleteRequest(plan: FreeUpPlan): PendingIntent {
        require(plan.removable.isNotEmpty() && approved?.removable.orEmpty().containsAll(plan.removable))
        requested += plan
        return PendingIntent.getActivity(context, 0, Intent("app.parley.fake.DELETE"), PendingIntent.FLAG_IMMUTABLE)
    }

    override suspend fun confirmRemoved(plan: FreeUpPlan): Long {
        confirmed += plan
        if (!removes) return 0
        plan.removable.forEach { gone -> recordings.change(gone.id) { it.copy(localUri = null) } }
        return plan.bytes
    }
}

class FakeAudio : AudioAccess {
    override fun playbackUri(recording: Recording) =
        recording.localUri ?: recording.remote?.let { "${AudioAccess.REMOTE_SCHEME}://${it.fileId}" }
    override suspend fun openForDecoding(recording: Recording) = checkNotNull(playbackUri(recording))
    override fun releaseTemp(uri: String) = Unit
}

class FakeTranscription(private val transcripts: FakeTranscripts) : TranscriptionController {
    override val state = MutableStateFlow(TranscriptionState())
    override val models = MutableStateFlow<ModelState>(ModelState.Ready)
    override val modelBytesOnPhone = MutableStateFlow(100_598_125L)
    override val geminiKeySet = MutableStateFlow(false)
    val voices = MutableStateFlow(VoiceprintInfo(ownerLearned = true, ownerSamples = 6, contacts = 14))
    var keyCheck = GeminiKeyCheck.VALID
    val asked = mutableListOf<Pair<String, Engine?>>()
    val askedIn = mutableListOf<Pair<String, String>>()
    var languageChanges = 0
    var queueings = 0
    var keyCheckGate: CompletableDeferred<Unit>? = null
    var rescheduled = 0

    override fun downloadModels(allowMetered: Boolean) { if (models.value != ModelState.Ready) models.value = ModelState.Downloading(0, 100_598_125) }
    override suspend fun languagesChanged() { languageChanges++ }
    override fun cancelModelDownload() { models.value = ModelState.Missing }
    override suspend fun deleteModels() { models.value = ModelState.Missing }
    override fun transcribe(recordingId: String, engine: Engine?, language: String?) {
        asked += recordingId to engine
        language?.let { askedIn += recordingId to it }
    }
    override fun transcribeAllMissing() = Unit
    override fun cancelAll() { state.value = TranscriptionState() }
    override suspend fun reschedule() { rescheduled++ }
    override suspend fun queueWaiting() { queueings++ }
    override fun voiceprints() = voices
    override suspend fun forgetVoiceprints() { voices.value = VoiceprintInfo(false, 0, 0) }
    override fun swapSpeakers(recordingId: String) =
        transcripts.relabelNow(recordingId, mapOf(Speaker.ME to Speaker.OTHER, Speaker.OTHER to Speaker.ME))
    override fun identifyMe(recordingId: String, me: Speaker) {
        val other = if (me == Speaker.VOICE_1) Speaker.VOICE_2 else Speaker.VOICE_1
        transcripts.relabelNow(recordingId, mapOf(me to Speaker.ME, other to Speaker.OTHER))
    }
    override suspend fun setGeminiKey(key: String): GeminiKeyCheck {
        keyCheckGate?.await()
        return keyCheck.also { if (it == GeminiKeyCheck.VALID) geminiKeySet.value = true }
    }
    override suspend fun clearGeminiKey() { geminiKeySet.value = false }

    override val geminiModels = MutableStateFlow(GeminiModels())
    var modelsReachable = true
    override suspend fun refreshGeminiModels() = modelsReachable
    override suspend fun forgetGeminiRefusals() = geminiModels.update { it.copy(refused = emptySet()) }
}

/** Nothing is ready until a test says so. */
class FakeUpdates : UpdateController {
    override val state = MutableStateFlow(UpdateState(supported = true))
    var step: InstallStep = InstallStep.Failed
    /** Set to hold [install] or [checkNow] while it "works". */
    var gate: CompletableDeferred<Unit>? = null
    var checks = 0
    var opens = 0
    var installs = 0
    var reschedules = 0
    val downloads = mutableListOf<Boolean>()

    override suspend fun checkNow() {
        checks++
        state.update { it.copy(checking = true, problem = null) }
        gate?.await()
        state.update { it.copy(checking = false, lastCheckedAt = Instant.now()) }
    }
    override suspend fun opened() { opens++ }
    override fun download(allowMetered: Boolean) { downloads += allowMetered }
    override suspend fun install(): InstallStep {
        installs++
        gate?.await()
        return step
    }
    override suspend fun reschedule() { reschedules++ }
}
