package app.parley.speech

import android.util.Log
import androidx.work.ExistingWorkPolicy
import app.parley.core.AudioLocation
import app.parley.core.CallLanguages
import app.parley.core.Engine
import app.parley.core.GeminiKeyCheck
import app.parley.core.GeminiModels
import app.parley.core.ModelState
import app.parley.core.RecordingRepository
import app.parley.core.SettingsRepository
import app.parley.core.Speaker
import app.parley.core.TranscribeWhen
import app.parley.core.TranscriptRepository
import app.parley.core.TranscriptStatus
import app.parley.core.TranscriptionController
import app.parley.core.TranscriptionState
import app.parley.core.VoiceprintInfo
import app.parley.speech.gemini.GeminiCatalogue
import app.parley.speech.gemini.GeminiEngine
import app.parley.speech.gemini.GeminiException
import app.parley.speech.gemini.GeminiKeyStore
import app.parley.speech.gemini.GeminiQuota
import app.parley.speech.models.ModelStore
import app.parley.speech.voice.VoiceBook
import app.parley.speech.work.Priority
import app.parley.speech.work.RequestQueue
import app.parley.speech.work.ScratchStore
import app.parley.speech.work.SpeechWork
import app.parley.speech.work.TranscriptionRunner
import app.parley.speech.work.edits
import app.parley.speech.work.isNewCall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant

internal class SpeechController(
    private val recordings: RecordingRepository,
    private val transcripts: TranscriptRepository,
    private val settings: SettingsRepository,
    private val queue: RequestQueue,
    private val runner: TranscriptionRunner,
    private val work: SpeechWork,
    private val modelStore: ModelStore,
    private val voices: VoiceBook,
    private val scratch: ScratchStore,
    private val gemini: GeminiEngine,
    private val geminiKey: GeminiKeyStore,
    private val quota: GeminiQuota,
    private val catalogue: GeminiCatalogue,
    private val scope: CoroutineScope,
    private val now: () -> Instant = Instant::now,
) : TranscriptionController {
    override val state: StateFlow<TranscriptionState> = runner.state
    override val models: StateFlow<ModelState> = modelStore.state
    override val modelBytesOnPhone: StateFlow<Long> = modelStore.bytesOnPhone
    override val geminiKeySet: StateFlow<Boolean> = geminiKey.isSet

    /** Picks up after the last process: a download or a transcription may have been cut off. */
    fun start() = background {
        runner.prepare()
        settings.current().callLanguages.let { if (it.isNotEmpty()) modelStore.choose(CallLanguages.files(it)) }
        if (work.downloadPending()) modelStore.markWaiting()
        // A call that was being worked on when the process died is in the queue again, but its work may be gone.
        queueWaiting()
    }

    private val survive = CoroutineExceptionHandler { _, e -> Log.w("ParleySpeech", "Not done: ${e.javaClass.simpleName}") }

    /** Nobody waits for the outcome, so a failure must not take the app down with it. */
    private fun background(action: suspend () -> Unit) { scope.launch(Dispatchers.IO + survive) { action() } }

    override fun downloadModels(allowMetered: Boolean) {
        if (modelStore.state.value == ModelState.Ready) return
        modelStore.markWaiting()
        work.startDownload(allowMetered)
    }

    override fun cancelModelDownload() = background {
        work.cancelDownload()
        modelStore.markCancelled()
    }

    override suspend fun deleteModels() {
        work.cancelDownload()
        runner.alone { withContext(Dispatchers.IO) { modelStore.delete() } }
    }

    override suspend fun languagesChanged() = withContext(Dispatchers.IO + NonCancellable) {
        // The download was for other files.
        work.cancelDownload()
        runner.alone {
            // Read here, so that of two changes in a row the last one stands.
            val languages = settings.current().callLanguages
            // Nothing chosen is no reason to delete anything.
            if (languages.isNotEmpty()) {
                val needed = CallLanguages.files(languages)
                val known = CallLanguages.files(CallLanguages.ALL.map { it.code }.toSet())
                modelStore.choose(needed, unwanted = known.filter { file -> needed.none { it.path == file.path } })
            }
        }
        reschedule()
    }

    /** What was waiting for the models can go ahead. */
    suspend fun onModelsReady() = reschedule()

    override fun transcribe(recordingId: String, engine: Engine?, language: String?) = background {
        val recording = recordings.get(recordingId) ?: return@background
        // The user has agreed to lose the corrections made so far, but not any that follow.
        // For a call that is only in Drive the app has also asked whether Gemini may have it.
        val fromDrive = engine == Engine.GEMINI && recording.localUri == null
        queue.add(recordingId, engine, Priority.BY_HAND, recording.transcriptStatus, transcripts.get(recordingId).edits(), fromDrive, language)
        if (state.value.current?.recordingId != recordingId) runner.setStatus(recordingId, TranscriptStatus.QUEUED)
        startRequests(soon = true)
        runner.makeWay()
        runner.refresh()
    }

    override fun transcribeAllMissing() = background {
        // Those that failed before are missing a transcript too, though no schedule tries them again.
        val failed = recordings.library().first().map { it.recording }
            .filter { it.transcriptStatus == TranscriptStatus.FAILED && it.location != AudioLocation.MISSING }
        for (recording in recordings.pendingTranscription() + failed) {
            if (queue.contains(recording.id) || runner.isEdited(recording.id)) continue
            queue.add(recording.id, null, Priority.BULK, recording.transcriptStatus)
            runner.setStatus(recording.id, TranscriptStatus.QUEUED)
        }
        startRequests(soon = false)
        runner.refresh()
    }

    private fun startRequests(soon: Boolean) = work.startRequests(running = runner.busy, soon)

    override fun cancelAll() = background {
        val waiting = queue.all()
        queue.clear()
        queue.cancelledAt = now()
        work.cancelTranscription()
        runner.alone {
            for (request in waiting) runner.setStatus(request.recordingId, request.before)
            for (left in recordings.pendingTranscription().filter { it.transcriptStatus == TranscriptStatus.QUEUED }) {
                runner.setStatus(left.id, TranscriptStatus.NONE)
            }
            scratch.clearAll()
        }
        // The schedule still stands, but it must not start again under the user's hands.
        if (settings.current().transcribeWhen != TranscribeWhen.MANUAL) work.startBacklog(AFTER_CANCEL, ExistingWorkPolicy.REPLACE)
        runner.refresh()
    }

    override suspend fun reschedule() = withContext(Dispatchers.IO) {
        if (settings.current().transcribeWhen == TranscribeWhen.MANUAL) {
            work.cancelBacklog()
            for (request in queue.all().filter { it.priority == Priority.NEW_CALL }) {
                queue.remove(request)
                runner.setStatus(request.recordingId, request.before)
            }
        }
        // Requests may have been waiting for the models, a key or a setting.
        if (queue.size() > 0) startRequests(soon = false)
        queueWaiting()
    }

    override suspend fun queueWaiting() = withContext(Dispatchers.IO) {
        val current = settings.current()
        val pending = if (current.transcribeWhen == TranscribeWhen.MANUAL) emptyList() else runner.waiting()
        val cancelled = queue.cancelledAt
        // Marked as queued without being in the queue: picked by the backlog, which then never got to finish it.
        val queued = queue.all().mapTo(mutableSetOf()) { it.recordingId }
        val new = pending.map { if (it.transcriptStatus == TranscriptStatus.QUEUED && it.id !in queued) it.copy(transcriptStatus = TranscriptStatus.NONE) else it }
            .filter { isNewCall(it, current, now(), cancelled) }
        for (recording in new) {
            queue.add(recording.id, null, Priority.NEW_CALL, recording.transcriptStatus)
            runner.setStatus(recording.id, TranscriptStatus.QUEUED)
        }
        // Also when nothing is new: the process may have died between queueing a call and starting the work.
        if (new.isNotEmpty() || queue.size() > 0 && !work.requestsScheduled()) startRequests(soon = new.isNotEmpty())
        if (pending.isNotEmpty()) work.startBacklog()
        runner.refresh()
    }

    override fun voiceprints(): Flow<VoiceprintInfo> = voices.info

    override suspend fun forgetVoiceprints() = runner.alone {
        withContext(Dispatchers.IO) {
            voices.forgetAll()
            // Half-finished calls hold voices too.
            scratch.clearAll()
        }
    }

    override fun swapSpeakers(recordingId: String) = background { runner.swapSpeakers(recordingId) }

    override fun identifyMe(recordingId: String, me: Speaker) = background { runner.identifyMe(recordingId, me) }

    override suspend fun setGeminiKey(key: String): GeminiKeyCheck = withContext(Dispatchers.IO) {
        val trimmed = key.trim()
        val result = if (trimmed.isEmpty()) GeminiKeyCheck.INVALID else gemini.check(trimmed)
        if (result == GeminiKeyCheck.VALID) {
            // Whoever left while Google was being asked did not mean to leave a key behind.
            ensureActive()
            geminiKey.save(trimmed)
            quota.reset()
            catalogue.reset()
            runner.onNewKey()
            if (queue.size() > 0) startRequests(soon = false)
        }
        result
    }

    override suspend fun clearGeminiKey() = withContext(Dispatchers.IO) {
        geminiKey.clear()
        catalogue.reset()
    }

    override val geminiModels: StateFlow<GeminiModels> = catalogue.models

    override suspend fun refreshGeminiModels(): Boolean = withContext(Dispatchers.IO) {
        if (catalogue.isFresh()) return@withContext true
        try {
            val key = geminiKey.read() ?: return@withContext false
            val listed = gemini.models(key)
            // The key may have been removed or replaced meanwhile.
            (geminiKey.read() == key).also { if (it) catalogue.save(listed) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("ParleySpeech", "No list of models: ${(e as? GeminiException)?.kind ?: e.javaClass.simpleName}")
            false
        }
    }

    override suspend fun forgetGeminiRefusals() = withContext(Dispatchers.IO) {
        catalogue.forgetRefusals()
        // What Google said about the key may have been about the model.
        runner.onNewKey()
    }

    private companion object { val AFTER_CANCEL: Duration = Duration.ofHours(6) }
}
