package app.parley.speech.work

import android.util.Log
import androidx.work.NetworkType
import app.parley.core.AudioLocation
import app.parley.core.Engine
import app.parley.core.Recording
import app.parley.core.RecordingRepository
import app.parley.core.SettingsRepository
import app.parley.core.Speaker
import app.parley.core.TranscribeWhen
import app.parley.core.Transcript
import app.parley.core.TranscriptRepository
import app.parley.core.TranscriptStatus
import app.parley.core.TranscriptionFailure
import app.parley.core.TranscriptionJob
import app.parley.core.TranscriptionState
import app.parley.core.WaitingFor
import app.parley.speech.gemini.GeminiException
import app.parley.speech.gemini.GeminiException.Kind
import app.parley.speech.voice.VoiceBook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

internal interface NetworkStatus {
    /** Connected, and Android has seen that the internet is really behind it. */
    val online: Boolean
    val unmetered: Boolean
}

/** How a pass ended, and so when the next should come. */
internal data class PassEnd(
    /** Something went wrong that may be over in a while. */
    val retry: Boolean = false,
    /** Something was left because there was no such network. */
    val network: NetworkType? = null,
    /** Something was left until Gemini has quota again. */
    val quotaAt: Instant? = null,
)

/** Whether Gemini can be asked, with the model the user has chosen or, for null, with our own. */
internal fun interface GeminiAvailability {
    /** When there is quota again, or null when there is some now. */
    fun blockedUntil(model: String?): Instant?
    /** Google does not let the user have the model. Only another choice helps. */
    fun isRefused(model: String?): Boolean = false
}

/** Transcribes one recording at a time, whichever worker asks, and saves after each. */
internal class TranscriptionRunner(
    private val recordings: RecordingRepository,
    private val transcripts: TranscriptRepository,
    private val settings: SettingsRepository,
    private val queue: RequestQueue,
    private val transcriber: RecordingTranscriber,
    private val engines: SpeechEngines,
    private val geminiKeySet: () -> Boolean,
    private val gemini: GeminiAvailability,
    private val voices: VoiceBook,
    private val scratch: ScratchStore,
    private val network: NetworkStatus,
    /** Did the last process end for a reason that has nothing to do with what it was working on? */
    private val endedFromOutside: () -> Boolean = { false },
) {
    private val _state = MutableStateFlow(TranscriptionState())
    val state: StateFlow<TranscriptionState> = _state

    private val namer = VoiceNamer(voices, transcripts)
    private val edits = HandEdits(transcripts)
    /** Held while a recording is worked on. */
    private val lock = Mutex()
    /** Held, briefly, while a transcript and its voices change together. */
    private val saves = Mutex()
    private var prepared = false
    private val runs = AtomicInteger()
    /** How many wait in [alone] for the work to pause. */
    private val pauses = AtomicInteger()
    @Volatile private var current: Current? = null

    /** Why the requests, and the rest of the library, were left when last looked at. */
    @Volatile private var requestsWaitFor: WaitingFor? = null
    @Volatile private var backlogWaitsFor: WaitingFor? = null

    /** Statuses that the library has not taken yet. */
    private val unwritten = ConcurrentHashMap<String, TranscriptStatus>()
    /** Whose audio could not be fetched. They come last, so that they cannot hold up the others. */
    private val unreachable: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Whose audio turned out to be gone from the phone, whatever the library still says. */
    private val foundInDrive: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private fun isFromDrive(recording: Recording) = recording.location == AudioLocation.CLOUD_ONLY || recording.id in foundInDrive

    private class Current(val request: Request, val job: Job)
    private class Yield : CancellationException("Something else comes first")

    private sealed interface Outcome {
        data object Done : Outcome
        data object Yielded : Outcome
        /** Nothing to do until the user or a download changes something. */
        data class Waiting(val reason: WaitingFor?) : Outcome
        data class NeedsNetwork(val type: NetworkType) : Outcome
        data class NeedsQuota(val at: Instant) : Outcome
        data class TryLater(val endPass: Boolean = false) : Outcome
    }

    /** Google has refused the key. Asking again would only spend the battery, until there is another. */
    @Volatile private var keyRefused = false

    val busy get() = current != null

    fun onNewKey() { keyRefused = false }

    /** After a crash: what was running goes back in the queue. Once per process, before anything runs. */
    suspend fun prepare() = lock.withLock { prepareLocked() }

    private suspend fun prepareLocked() {
        if (prepared) return
        // A call that was cut off because the phone, or the user, closed the app has not failed.
        if (endedFromOutside()) {
            recordings.library().first().map { it.recording }.filter { it.transcriptStatus == TranscriptStatus.RUNNING }
                .forEach { queue.setAttempts(it.id, (queue.attempts(it.id) - 1).coerceAtLeast(0)) }
        }
        recordings.resetInterrupted()
        prepared = true
        refresh()
    }

    /** Works through the requests and, when [backlog] is set, through every other recording without a transcript. */
    suspend fun run(backlog: Boolean, onExplicit: suspend () -> Unit = {}): PassEnd {
        val pass = Pass(backlog)
        requestsWaitFor = null
        if (backlog) backlogWaitsFor = null
        runs.incrementAndGet()
        try {
            lock.withLock {
                prepareLocked()
                saves.withLock { namer.nameWhatIsKnown() }
            }
            while (true) {
                // Taken anew for each recording, so that whoever waits for a pause gets one.
                val more = lock.withLock {
                    if (pauses.get() > 0) return@withLock true
                    writeStatuses()
                    val request = pass.next() ?: return@withLock false
                    if (request.explicit) onExplicit()
                    pass.note(request, process(request, pass))
                }
                if (!more) break
                if (pauses.get() > 0) yield()
            }
        } finally {
            withContext(NonCancellable) {
                lock.withLock { if (runs.decrementAndGet() == 0) engines.release() }
                writeStatuses()
                refresh()
            }
        }
        return if (unwritten.isEmpty()) pass.end else pass.end.copy(retry = true)
    }

    /** One pass over the queue: what it has to leave out, and what for. */
    private inner class Pass(private val backlog: Boolean) {
        var end = PassEnd()
            private set
        private val skip = mutableSetOf<String>()
        private var fetchFailures = 0
        private var cloudIsOver = false
        /** The phone's own model is not here, so only calls that Gemini may get can go on. */
        private var phoneIsOver = false
        private var backlogOver = !backlog
        /** Is the last pick from the backlog a call whose audio is only in Drive? */
        private var pickedFromDrive = false
        /** And is it one that Gemini may get? */
        private var pickedForGemini = false

        suspend fun next(): Request? {
            nextRequest()?.let { return it }
            if (backlogOver || settings.current().transcribeWhen == TranscribeWhen.MANUAL) return null
            val left = recordings.pendingTranscription().filter { it.id !in skip }
            val (possible, metered) = left.partition { mayFetchUnasked(it, network.unmetered) }
            if (metered.any { !edits.has(it.id) }) {
                need(NetworkType.UNMETERED)
                backlogWaitsFor = WaitingFor.NETWORK
            }
            val now = settings.current()
            fun isForGemini(recording: Recording) = mayAskGemini(null, false, now, recording, isFromDrive(recording))
            return possible.filterNot { cloudIsOver && isFromDrive(it) || phoneIsOver && !isForGemini(it) }.sortedBy { it.id in unreachable }
                .firstOrNull { !edits.has(it.id) }?.also {
                    pickedFromDrive = isFromDrive(it)
                    pickedForGemini = isForGemini(it)
                }?.let { Request(null, it.id, null, Priority.BULK, it.transcriptStatus) }
        }

        fun nextRequest() = queue.all().filter { it.recordingId !in skip }.minByOrNull { it.recordingId in unreachable }

        /** Returns false when the pass is over. */
        fun note(request: Request, outcome: Outcome): Boolean {
            if (outcome != Outcome.Yielded) fetchFailures = if (request.recordingId in unreachable) fetchFailures + 1 else 0
            // Three in a row are not about the recordings: the account or Drive itself is in trouble.
            if (fetchFailures >= 3) cloudIsOver = true
            if (outcome == Outcome.Done || outcome == Outcome.Yielded) return true
            skip += request.recordingId
            when (outcome) {
                is Outcome.NeedsNetwork -> need(outcome.type)
                is Outcome.NeedsQuota -> end = end.copy(quotaAt = listOfNotNull(end.quotaAt, outcome.at).min())
                is Outcome.TryLater -> end = end.copy(retry = true)
                else -> Unit
            }
            val reason = when (outcome) {
                is Outcome.Waiting -> outcome.reason
                is Outcome.NeedsNetwork -> WaitingFor.NETWORK
                is Outcome.NeedsQuota -> WaitingFor.GEMINI_QUOTA
                is Outcome.TryLater -> WaitingFor.STORAGE.takeIf { outcome.endPass }
            }
            if (request.seq != null) requestsWaitFor = requestsWaitFor ?: reason else backlogWaitsFor = reason
            if (outcome is Outcome.TryLater) return !outcome.endPass
            // What one recording of the backlog lacks, the others lack too, except that some may still go to Gemini.
            if (request.seq == null) when {
                reason == WaitingFor.MODEL && !pickedForGemini -> phoneIsOver = true
                pickedFromDrive -> cloudIsOver = true
                else -> backlogOver = true
            }
            return true
        }

        /** Any network at all is the weaker wish: when it comes, the next pass sees what is still missing. */
        private fun need(type: NetworkType) {
            if (end.network != NetworkType.CONNECTED) end = end.copy(network = type)
        }
    }

    /** A request by hand does not wait for work nobody asked for. That goes on afterwards from its last saved part. */
    fun makeWay() {
        current?.takeIf { it.request.priority != Priority.BY_HAND }?.job?.cancel(Yield())
    }

    /** Interrupts the current recording and does [action] while nothing is running. */
    suspend fun <T> alone(action: suspend () -> T): T {
        // Counted first: a recording that is being picked at this moment sees it and gives way too.
        pauses.incrementAndGet()
        try {
            current?.job?.cancel(Yield())
            return lock.withLock { saves.withLock { action() } }
        } finally {
            pauses.decrementAndGet()
        }
    }

    /** The user says the sides of this call are reversed. */
    suspend fun swapSpeakers(id: String) = correct(id, SWAP, SWAP) { voices.swap(id) }

    /** The user says which voice is theirs. That may put names in other calls too. */
    suspend fun identifyMe(id: String, me: Speaker) {
        require(me == Speaker.VOICE_1 || me == Speaker.VOICE_2)
        val change = naming(firstIsMe = me == Speaker.VOICE_1)
        correct(id, change, change.entries.associate { it.value to it.key }) {
            if (settings.current().voiceRecognition) voices.identify(id, firstIsMe = me == Speaker.VOICE_1)
        }
        saves.withLock { namer.nameWhatIsKnown() }
    }

    /**
     * Changes the transcript and what was learned from the call, both or neither. It does not wait for the recording being
     * worked on, unless that is this very call: then the work starts again, and goes by what the user has said.
     */
    private suspend fun correct(id: String, change: Map<Speaker, Speaker>, back: Map<Speaker, Speaker>, learn: suspend () -> Unit) =
        withContext(NonCancellable) {
            saves.withLock {
                current?.takeIf { it.request.recordingId == id }?.job?.cancel(Yield())
                transcripts.relabel(id, change)
                try {
                    learn()
                } catch (e: Exception) {
                    transcripts.relabel(id, back)
                    throw e
                }
            }
        }

    /** What the library lacks a transcript for, except where the user has corrected an older one by hand. */
    suspend fun waiting(): List<Recording> = recordings.pendingTranscription().filterNot { edits.has(it.id) }

    suspend fun isEdited(id: String) = edits.has(id)

    /** Has the user made corrections that this work was not told it may replace? */
    private suspend fun editsWin(id: String) = edits.now(id).let { it != null && it != queue.replaceableEdits(id) }

    /** The call keeps the transcript it has: the user corrected it, or it came from Drive. */
    private suspend fun leaveAsIs(request: Request): Outcome {
        edits.onSaved(request.recordingId)
        setStatusBack(request)
        finished(request)
        return Outcome.Done
    }

    /** Works out again what is queued and what it waits for. */
    suspend fun refresh() {
        val running = current?.request
        val now = running?.recordingId
        val requests = queue.all().count { it.recordingId != now }
        val scheduled = settings.current().transcribeWhen != TranscribeWhen.MANUAL
        // The rest of the library has its turn later, not after this request.
        val rest = if (requests == 0 && scheduled && running?.seq == null) waiting().count { it.id != now } else 0
        val reason = when {
            now != null || requests + rest == 0 -> null
            requests > 0 -> requestsWaitFor ?: WaitingFor.MODEL.takeIf { noEngine() }
            else -> backlogWaitsFor ?: WaitingFor.CHARGING
        }
        _state.update { TranscriptionState(it.current?.takeIf { job -> job.recordingId == now }, requests + rest, reason, it.failures) }
    }

    private suspend fun noEngine() = !engines.present &&
        settings.current().let { !(geminiKeySet() && it.geminiEnabled) || gemini.isRefused(it.geminiModel) }

    private suspend fun process(request: Request, pass: Pass): Outcome = try {
        coroutineScope {
            // Known before it begins, so that whoever wants to stop it finds it.
            val job = async(start = CoroutineStart.LAZY) { attempt(request) }
            current = Current(request, job)
            job.start()
            refresh()
            // Asked for by hand while this one was being picked.
            if (pass.nextRequest()?.priority == Priority.BY_HAND) makeWay()
            if (pauses.get() > 0) job.cancel(Yield())
            try {
                job.await()
            } catch (_: Yield) {
                Outcome.Yielded
            }
        }
    } finally {
        // Out here it also runs when the work is stopped before the wait for it, and only once it can report no more progress.
        current = null
        withContext(NonCancellable) { refresh() }
    }

    private suspend fun attempt(request: Request): Outcome {
        val id = request.recordingId
        val recording = recordings.get(id)
        if (recording == null) {
            finished(request)
            return Outcome.Done
        }
        if (editsWin(id)) return leaveAsIs(request)
        // Nothing here has saved a transcript since this was asked for, so one came from Drive.
        if (recording.transcriptStatus == TranscriptStatus.DONE && !request.replaces) return leaveAsIs(request)
        if (recording.location == AudioLocation.MISSING) return giveUp(request, TranscriptionFailure.AUDIO)

        // What can be seen beforehand to lead nowhere is not begun, let alone downloaded.
        val now = settings.current()
        val mayAsk = mayAskGemini(request.engine, request.fromDrive, now, recording, isFromDrive(recording))
        val languages = languagesFor(request.language, now.callLanguages)
        val ready = languages.isNotEmpty() && engines.ready(languages)
        var plan = enginesFor(request.engine, mayAsk, geminiKeySet() && !keyRefused, ready, request.replaces)
        // Asked for Gemini when the audio was still on the phone. The user has to be asked again, not made to wait.
        if (plan.isEmpty() && request.engine == Engine.GEMINI && !mayAsk && request.replaces) {
            return giveUp(request, TranscriptionFailure.GEMINI_OTHER)
        }
        if (plan.isEmpty()) return Outcome.Waiting(WaitingFor.MODEL.takeIf { request.engine != Engine.GEMINI || !request.replaces })
        val refused = Engine.GEMINI in plan && gemini.isRefused(now.geminiModel)
        if (refused) {
            plan = plan - Engine.GEMINI
            if (plan.isEmpty()) return withoutModel(request)
        }
        val blocked = if (Engine.GEMINI in plan) gemini.blockedUntil(now.geminiModel) else null
        if (blocked != null) {
            plan = plan - Engine.GEMINI
            if (plan.isEmpty()) {
                fail(id, TranscriptionFailure.GEMINI_QUOTA)
                return Outcome.NeedsQuota(blocked)
            }
        }
        val unasked = !request.explicit
        when {
            recording.location == AudioLocation.CLOUD_ONLY && unasked && !network.unmetered -> return Outcome.NeedsNetwork(NetworkType.UNMETERED)
            (recording.location == AudioLocation.CLOUD_ONLY || Engine.ON_DEVICE !in plan) && !network.online ->
                return Outcome.NeedsNetwork(NetworkType.CONNECTED)
        }
        if (queue.attempts(id) >= MAX_ATTEMPTS) return giveUp(request, TranscriptionFailure.OTHER)

        // Counted before it starts, so that a recording that kills the process is not tried for ever.
        queue.setAttempts(id, queue.attempts(id) + 1)
        _state.update { it.copy(failures = it.failures - id) }
        val before = transcripts.get(id)
        setStatus(id, TranscriptStatus.RUNNING)
        try {
            // A saved part is progress: a long call may be interrupted any number of times.
            val parts = scratch.open(id) { queue.setAttempts(id, 1) }
            val consent = GeminiConsent(elsePhone = ready && request.engine == null, { settings.current().geminiModel }) { fromDrive ->
                if (fromDrive) foundInDrive += id
                geminiKeySet() && mayAskGemini(request.engine, request.fromDrive, settings.current(), recording, fromDrive)
            }
            val result = transcriber.transcribe(recording, plan, languages, now.voiceRecognition, parts, consent) { phase, percent ->
                _state.update { it.copy(current = TranscriptionJob(id, phase, percent)) }
            }
            unreachable -= id
            val job = currentCoroutineContext().job
            if (!withContext(NonCancellable) { save(request, result, before, job) }) return leaveAsIs(request)
            // The phone has stepped in because nobody agreed to send this call from Drive. Waiting would not change that.
            if (request.engine == Engine.GEMINI && !mayAsk || refusedFromDrive(request)) {
                fail(id, TranscriptionFailure.GEMINI_OTHER)
                finished(request)
                return Outcome.Done
            }
            return afterSave(request, result.geminiFailure?.kind ?: Kind.MODEL_REFUSED.takeIf { refused } ?: Kind.DAY_QUOTA.takeIf { blocked != null })
        } catch (e: Throwable) {
            // However this ended, the call has a transcript now that must not be made again.
            if (withContext(NonCancellable) { runCatching { transcripts.get(id).isAnotherThan(before) }.getOrDefault(false) }) {
                withContext(NonCancellable) { leaveAsIs(request) }
                currentCoroutineContext().ensureActive()
                return Outcome.Done
            }
            currentCoroutineContext().job.let { if (it.isCancelled) withContext(NonCancellable) { putBack(request) } }
            currentCoroutineContext().ensureActive()
            // Only the kind of failure: messages may quote file names, which hold callers' names.
            Log.w(TAG, "Transcription failed: ${(e as? GeminiException)?.kind ?: e.javaClass.simpleName}")
            return afterFailure(request, e)
        }
    }

    /** Asked by hand for Gemini while the audio was on the phone, and now it would have to come from Drive. */
    private suspend fun refusedFromDrive(request: Request): Boolean {
        if (request.engine != Engine.GEMINI || request.recordingId !in foundInDrive) return false
        val recording = recordings.get(request.recordingId) ?: return false
        return !mayAskGemini(request.engine, request.fromDrive, settings.current(), recording, fromDrive = true)
    }

    /**
     * Google does not let the user have the chosen model, and there is no other engine. An existing transcript stays; a call
     * without one waits for the phone's own model or another choice.
     */
    private suspend fun withoutModel(request: Request): Outcome {
        if (request.replaces) return giveUp(request, TranscriptionFailure.GEMINI_MODEL)
        fail(request.recordingId, TranscriptionFailure.GEMINI_MODEL)
        return Outcome.Waiting(WaitingFor.MODEL)
    }

    /** Trouble that has nothing to do with the recording does not count against it. */
    private suspend fun afterFailure(request: Request, e: Throwable): Outcome {
        val id = request.recordingId
        if (e is GeminiException && e.kind == Kind.MODEL_REFUSED) return withoutModel(request).also { if (it is Outcome.Waiting) putBack(request) }
        val outcome: Outcome? = when (e) {
            is UnreachableAudio -> {
                unreachable += id
                Outcome.TryLater()
            }
            is NoRoom -> Outcome.TryLater(endPass = true)
            is NotSaved -> Outcome.TryLater()
            is GeminiException -> afterGemini(e.kind)
            else -> null
        }
        val failure = when (e) {
            is UnreachableAudio, is UnreadableAudio -> TranscriptionFailure.AUDIO
            is GeminiException -> e.kind.failure()
            else -> TranscriptionFailure.OTHER
        }
        val refused = e is GeminiException && e.kind == Kind.NOT_ALLOWED
        if (refused && request.replaces && refusedFromDrive(request)) return giveUp(request, failure)
        if (outcome == null && queue.attempts(id) >= MAX_ATTEMPTS) return giveUp(request, failure)
        // Doing as the user has set is no failure.
        if (!refused) fail(id, failure)
        if (outcome != null) {
            putBack(request)
            return outcome
        }
        setStatus(id, waitingStatus(request))
        return Outcome.TryLater()
    }

    /** What to do about a failure of Gemini that is not about the call, or null when it is. */
    private suspend fun afterGemini(kind: Kind): Outcome? = when (kind) {
        Kind.DAY_QUOTA, Kind.MINUTE_QUOTA -> gemini.blockedUntil(settings.current().geminiModel)?.let { Outcome.NeedsQuota(it) } ?: Outcome.TryLater()
        Kind.BUSY, Kind.NOT_ALLOWED -> Outcome.TryLater()
        // Only another key helps, and entering one starts the queue again.
        Kind.BAD_KEY -> {
            keyRefused = true
            Outcome.Waiting(null)
        }
        Kind.NO_ANSWER, Kind.FATAL, Kind.MODEL_REFUSED -> null
    }

    private fun Kind.failure() = when (this) {
        Kind.DAY_QUOTA, Kind.MINUTE_QUOTA -> TranscriptionFailure.GEMINI_QUOTA
        Kind.BAD_KEY -> TranscriptionFailure.GEMINI_KEY
        Kind.MODEL_REFUSED -> TranscriptionFailure.GEMINI_MODEL
        else -> TranscriptionFailure.GEMINI_OTHER
    }

    private fun fail(id: String, failure: TranscriptionFailure) = _state.update { it.copy(failures = it.failures + (id to failure)) }

    /** The transcript could not be stored. */
    private class NotSaved(cause: Exception) : Exception(cause.javaClass.simpleName)

    /** Returns false, and changes nothing, if the user has edited the old transcript since, or there is another than [before]. */
    private suspend fun save(request: Request, result: Transcribed, before: Transcript?, job: Job): Boolean = saves.withLock {
        // The user has corrected this very call, or stopped it, since the work was done: it must not win over that.
        job.ensureActive()
        try {
            val replaceable = queue.replaceableEdits(request.recordingId)
            val saved = transcripts.save(result.transcript) { now ->
                now.edits().let { it == null || it == replaceable } && !now.isAnotherThan(before)
            }
            if (!saved) return false
            edits.onSaved(request.recordingId)
            unwritten -= request.recordingId
            recordings.get(request.recordingId)?.let { queue.onSaved(it.id, it.transcriptStatus) }
            when {
                result.voices != null && settings.current().voiceRecognition -> voices.save(result.voices)
                // Voices kept for naming the old transcript do not fit the new one.
                voices.get(request.recordingId)?.named == false -> voices.forget(request.recordingId)
            }
            namer.nameWhatIsKnown()
        } catch (e: Exception) {
            throw NotSaved(e)
        }
        true
    }

    /**
     * Asked by hand for Gemini and served by the phone, because Gemini was out of reach: the call has a transcript now, and
     * the request stays until Gemini has answered it. [kind]: why Gemini did not, or null when it did or was not asked.
     */
    private suspend fun afterSave(request: Request, kind: Kind?): Outcome {
        if (request.engine == Engine.GEMINI && kind != null) {
            fail(request.recordingId, kind.failure())
            afterGemini(kind)?.let { later ->
                queue.clearAttempts(request.recordingId)
                scratch.clear(request.recordingId)
                return later
            }
        }
        finished(request)
        return Outcome.Done
    }

    private fun waitingStatus(request: Request) =
        if (request.seq != null && queue.contains(request.recordingId)) TranscriptStatus.QUEUED else request.before

    /** The attempt does not count. */
    private suspend fun putBack(request: Request) {
        val id = request.recordingId
        queue.setAttempts(id, (queue.attempts(id) - 1).coerceAtLeast(0))
        setStatus(id, waitingStatus(request))
    }

    /** An up-to-date transcript stays as it was; without one the recording is marked as failed. */
    private suspend fun giveUp(request: Request, failure: TranscriptionFailure): Outcome {
        fail(request.recordingId, failure)
        setStatusBack(request, if (request.replaces) request.before else TranscriptStatus.FAILED)
        finished(request)
        return Outcome.Done
    }

    private fun finished(request: Request) {
        queue.remove(request)
        queue.clearAttempts(request.recordingId)
        scratch.clear(request.recordingId)
    }

    /**
     * Nothing came of [request]. A call that has a transcript all the same, because it came from Drive meanwhile, stays DONE:
     * otherwise it would be transcribed again.
     */
    suspend fun setStatusBack(request: Request, status: TranscriptStatus = request.before) {
        val isDone = recordings.get(request.recordingId)?.transcriptStatus == TranscriptStatus.DONE
        if (!isDone || request.replaces) setStatus(request.recordingId, status)
    }

    /** A status that cannot be written now is written later, so that no call is left looking as if it were being worked on. */
    suspend fun setStatus(id: String, status: TranscriptStatus) {
        unwritten[id] = status
        writeStatuses()
    }

    private suspend fun writeStatuses() {
        for ((id, status) in unwritten) {
            try {
                recordings.setTranscriptStatus(id, status)
                unwritten.remove(id, status)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Status not written: ${e.javaClass.simpleName}")
            }
        }
    }

    private companion object {
        const val TAG = "ParleySpeech"
        const val MAX_ATTEMPTS = 3
        val SWAP = mapOf(Speaker.ME to Speaker.OTHER, Speaker.OTHER to Speaker.ME)
    }
}
