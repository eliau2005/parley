package app.parley.speech

import androidx.work.NetworkType
import app.parley.core.Engine
import app.parley.core.GeminiRule
import app.parley.core.Recording
import app.parley.core.Settings
import app.parley.core.Speaker
import app.parley.core.TranscribeWhen
import app.parley.core.TranscriptStatus.DONE
import app.parley.core.TranscriptStatus.FAILED
import app.parley.core.TranscriptStatus.NONE
import app.parley.core.TranscriptStatus.QUEUED
import app.parley.core.TranscriptStatus.RUNNING
import app.parley.core.TranscriptionFailure
import app.parley.core.TranscriptionPhase
import app.parley.core.TranscriptionState
import app.parley.core.WaitingFor
import app.parley.speech.gemini.GeminiException
import app.parley.speech.voice.CallVoices
import app.parley.speech.voice.VoiceBook
import app.parley.speech.work.GeminiAvailability
import app.parley.speech.work.GeminiConsent
import app.parley.speech.work.NoRoom
import app.parley.speech.work.PassEnd
import app.parley.speech.work.Priority
import app.parley.speech.work.RecordingTranscriber
import app.parley.speech.work.RequestQueue
import app.parley.speech.work.Scratch
import app.parley.speech.work.ScratchStore
import app.parley.speech.work.Transcribed
import app.parley.speech.work.TranscriptionRunner
import app.parley.speech.work.UnreachableAudio
import app.parley.speech.work.UnreadableAudio
import app.parley.speech.work.edits
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.io.IOException
import java.time.Duration
import java.time.Instant
import kotlin.coroutines.CoroutineContext

@RunWith(RobolectricTestRunner::class)
class RunnerTest {
    @get:Rule val folder = TemporaryFolder()
    private val db by lazy { SpeechDb(RuntimeEnvironment.getApplication(), File(folder.root, "speech.db")) }
    private val queue by lazy { RequestQueue(db) }
    private val voices by lazy { VoiceBook(db, library) }
    private val parts by lazy { File(folder.root, "parts") }
    private val settings = FakeSettings()
    private val engines = FakeEngines()
    private val network = FakeNetwork()
    private var keySet = false
    private var blocked: Instant? = null
    private var refusedModel: String? = null
    private val availability = object : GeminiAvailability {
        override fun blockedUntil(model: String?) = blocked
        override fun isRefused(model: String?) = model != null && model == refusedModel
    }
    private var endedFromOutside = false
    private var consent = GeminiConsent { false }
    private val library = FakeLibrary(
        recording("new", NOW), recording("mid", NOW - Duration.ofDays(1)), recording("old", NOW - Duration.ofDays(2)),
    )

    private val served = mutableListOf<String>()
    private val spoken = mutableListOf<Set<String>>()
    private var work: suspend (Recording, List<Engine>, Scratch) -> Transcribed = { r, _, _ -> said(r) }
    private fun add(id: String, engine: Engine? = null, priority: Priority = Priority.BY_HAND) = queue.add(id, engine, priority, library.status(id))
    private fun gemini(kind: GeminiException.Kind) = GeminiException(kind, "")
    private val fine = PassEnd()
    private val again = PassEnd(retry = true)

    private fun said(r: Recording, voices: CallVoices? = null) = Transcribed(transcript(r.id, Speaker.ME), voices)

    private val runner by lazy {
        val transcriber = RecordingTranscriber { r, engines, languages, _, scratch, allowed, report ->
            served += r.id
            spoken += languages
            consent = allowed
            report(TranscriptionPhase.LISTENING, 50)
            work(r, engines, scratch)
        }
        TranscriptionRunner(
            library, library.asTranscripts, settings, queue, transcriber, engines, { keySet }, availability, voices, ScratchStore(parts), network,
            { endedFromOutside },
        )
    }

    @After fun close() = db.close()

    @Test fun requestsComeBeforeTheBacklogAndByHandBeforeAll() = runBlocking {
        add("mid", null, Priority.NEW_CALL)
        add("old", null, Priority.BY_HAND)
        assertEquals(fine, runner.run(backlog = true))
        assertEquals(listOf("old", "mid", "new"), served)
        assertTrue(library.rows.value.values.all { it.transcriptStatus == DONE })
        assertEquals(0, queue.size())
        assertNull(runner.state.value.current)
        assertEquals(1, engines.releases)
    }

    @Test fun withoutBacklogOnlyRequestsAreServed() = runBlocking {
        add("mid", null, Priority.NEW_CALL)
        runner.run(backlog = false)
        assertEquals(listOf("mid"), served)
        assertEquals(NONE, library.status("new"))
    }

    @Test fun aCallIsInTheLanguagesOfTheUserUnlessTheySayInWhichOne() = runBlocking {
        settings.update { it.copy(callLanguages = setOf("he", "en")) }
        add("mid")
        queue.add("old", Engine.ON_DEVICE, Priority.BY_HAND, library.status("old"), language = "en")
        // They have given this one up since.
        queue.add("new", Engine.ON_DEVICE, Priority.BY_HAND, library.status("new"), language = "xx")
        runner.run(backlog = false)
        assertEquals(listOf("mid", "old", "new"), served)
        assertEquals(listOf(setOf("he", "en"), setOf("en"), setOf("he", "en")), spoken)
    }

    @Test fun callsWaitForTheModelOfEveryChosenLanguage() = runBlocking {
        engines.languages = setOf("he")
        settings.update { it.copy(callLanguages = setOf("he", "en")) }
        add("mid")
        runner.run(backlog = false)
        assertTrue(served.isEmpty())
        assertEquals(WaitingFor.MODEL, runner.state.value.waitingFor)
        settings.update { it.copy(callLanguages = emptySet()) }
        runner.run(backlog = false)
        assertTrue("nobody was asked yet", served.isEmpty())
        engines.languages = setOf("en")
        settings.update { it.copy(callLanguages = setOf("en")) }
        runner.run(backlog = false)
        assertEquals(listOf("mid"), served)
    }

    @Test fun manualMeansNoBacklog() = runBlocking {
        settings.update { it.copy(transcribeWhen = TranscribeWhen.MANUAL) }
        runner.run(backlog = true)
        assertTrue(served.isEmpty())
    }

    @Test fun threeFailuresMarkItFailed() = runBlocking {
        work = { r, _, _ -> if (r.id == "mid") throw UnreadableAudio(IOException("caller name")) else said(r) }
        assertEquals(again, runner.run(backlog = true))
        assertEquals(NONE, library.status("mid"))
        assertEquals(TranscriptionFailure.AUDIO, runner.state.value.failures["mid"])
        assertEquals(DONE, library.status("old"))
        assertEquals(again, runner.run(backlog = true))
        assertEquals(fine, runner.run(backlog = true))
        assertEquals(FAILED, library.status("mid"))
        assertEquals(3, served.count { it == "mid" })
        runner.run(backlog = true)
        assertEquals(3, served.count { it == "mid" })
    }

    @Test fun askingByHandStartsTheCountAgain() = runBlocking {
        work = { _, _, _ -> throw IllegalStateException() }
        add("mid", null, Priority.BY_HAND)
        repeat(3) { runner.run(backlog = false) }
        assertEquals(FAILED, library.status("mid"))
        add("mid", null, Priority.BY_HAND)
        assertEquals(again, runner.run(backlog = false))
        assertEquals(4, served.size)
    }

    @Test fun recordingThatKillsTheProcessIsGivenUp() = runBlocking {
        add("mid", null, Priority.NEW_CALL)
        queue.setAttempts("mid", 3)
        runner.run(backlog = false)
        assertTrue(served.isEmpty())
        assertEquals(FAILED, library.status("mid"))
    }

    @Test fun beingStoppedByThePhoneDoesNotCountAgainstTheRecording() = runBlocking {
        add("mid", null, Priority.NEW_CALL)
        queue.setAttempts("mid", 3)
        queue.setAttempts("old", 2)
        library.setTranscriptStatus("mid", RUNNING)
        endedFromOutside = true
        runner.run(backlog = false)
        assertEquals(listOf("mid"), served)
        assertEquals(DONE, library.status("mid"))
        assertEquals("only the call that was being worked on", 2, queue.attempts("old"))
    }

    @Test fun failedGeminiKeepsTheOldTranscript() = runBlocking {
        keySet = true
        val before = transcript("mid", Speaker.OTHER)
        library.asTranscripts.save(before)
        work = { _, plan, _ -> assertEquals(listOf(Engine.GEMINI), plan); throw gemini(GeminiException.Kind.NO_ANSWER) }
        add("mid", Engine.GEMINI)
        repeat(3) { runner.run(backlog = false) }
        assertEquals(DONE, library.status("mid"))
        assertEquals(before, library.transcripts.value["mid"])
        assertEquals(0, queue.size())
        assertEquals(TranscriptionFailure.GEMINI_OTHER, runner.state.value.failures["mid"])
    }

    @Test fun troubleFromOutsideNeverCounts() = runBlocking {
        keySet = true
        library.asTranscripts.save(transcript("mid", Speaker.OTHER))
        add("mid", Engine.GEMINI)
        for (kind in listOf(GeminiException.Kind.BUSY, GeminiException.Kind.MINUTE_QUOTA, GeminiException.Kind.DAY_QUOTA)) {
            work = { _, _, _ -> throw gemini(kind) }
            repeat(4) { assertEquals(again, runner.run(backlog = false)) }
        }
        work = { _, _, _ -> throw UnreachableAudio(IOException()) }
        repeat(4) { assertEquals(again, runner.run(backlog = false)) }
        library.savesFail = true
        work = { r, _, _ -> said(r) }
        repeat(4) { assertEquals(again, runner.run(backlog = false)) }
        assertEquals(QUEUED, library.status("mid"))
        assertEquals(0, queue.attempts("mid"))
        assertEquals(1, queue.size())
    }

    @Test fun fullStorageEndsThePass() = runBlocking {
        work = { _, _, _ -> throw NoRoom() }
        assertEquals(again, runner.run(backlog = true))
        assertEquals(1, served.size)
        assertEquals(WaitingFor.STORAGE, runner.state.value.waitingFor)
        assertEquals(3, runner.state.value.queued)
    }

    @Test fun troubleWithTheCloudLeavesLocalCallsAlone() = runBlocking {
        val cloud = List(5) { recording("cloud$it", NOW + Duration.ofHours(it + 1L), local = false) }
        library.rows.value += cloud.associateBy { it.id }
        work = { r, _, _ -> if (r.localUri == null) throw UnreachableAudio(IOException()) else said(r) }
        assertEquals(again, runner.run(backlog = true))
        assertEquals(3, served.count { it.startsWith("cloud") })
        assertEquals(DONE, library.status("old"))
        served.clear()
        // The next pass begins with the ones it did not get to.
        runner.run(backlog = true)
        assertEquals(setOf("cloud0", "cloud1"), served.take(2).toSet())
    }

    @Test fun usedUpQuotaIsSeenBeforeAnythingIsOpened() = runBlocking {
        keySet = true
        engines.ready = false
        blocked = NOW + Duration.ofHours(5)
        settings.update { it.copy(geminiEnabled = true) }
        assertEquals(PassEnd(quotaAt = blocked), runner.run(backlog = true))
        assertTrue(served.isEmpty())
        assertEquals(WaitingFor.GEMINI_QUOTA, runner.state.value.waitingFor)
        engines.ready = true
        runner.run(backlog = true)
        assertEquals(3, served.size)
    }

    @Test fun byHandGeminiRequestOutlastsTheQuota() = runBlocking {
        keySet = true
        blocked = NOW + Duration.ofHours(5)
        work = { r, plan, _ -> plans += plan; said(r) }
        add("mid", Engine.GEMINI)
        // The phone steps in for now, and Gemini gets its turn later.
        assertEquals(PassEnd(quotaAt = blocked), runner.run(backlog = false))
        assertEquals(DONE, library.status("mid"))
        assertEquals(TranscriptionFailure.GEMINI_QUOTA, runner.state.value.failures["mid"])
        assertEquals(PassEnd(quotaAt = blocked), runner.run(backlog = false))
        assertEquals(1, queue.size())
        blocked = null
        assertEquals(fine, runner.run(backlog = false))
        assertEquals(listOf(listOf(Engine.ON_DEVICE), listOf(Engine.GEMINI)), plans)
        assertEquals(0, queue.size())
        assertTrue(runner.state.value.failures.isEmpty())
    }

    @Test fun refusedKeyIsNotTriedAgainUntilThereIsAnother() = runBlocking {
        keySet = true
        library.asTranscripts.save(transcript("mid", Speaker.OTHER))
        work = { _, _, _ -> throw gemini(GeminiException.Kind.BAD_KEY) }
        add("mid", Engine.GEMINI)
        repeat(3) { assertEquals(fine, runner.run(backlog = false)) }
        assertEquals(1, served.size)
        assertEquals(1, queue.size())
        assertEquals(TranscriptionFailure.GEMINI_KEY, runner.state.value.failures["mid"])
        runner.onNewKey()
        work = { r, _, _ -> said(r) }
        runner.run(backlog = false)
        assertEquals(0, queue.size())
    }

    /** Google turns the chosen model down at the first call that goes to it. */
    private suspend fun chooseModelThatIsRefused() {
        keySet = true
        settings.update { it.copy(geminiEnabled = true, geminiModel = "gone") }
        work = { r, plan, _ ->
            plans += plan
            assertEquals(settings.current().geminiModel, consent.model())
            if (Engine.GEMINI in plan && settings.current().geminiModel == "gone") {
                refusedModel = "gone"
                if (Engine.ON_DEVICE !in plan) throw gemini(GeminiException.Kind.MODEL_REFUSED)
                Transcribed(transcript(r.id, Speaker.ME), null, gemini(GeminiException.Kind.MODEL_REFUSED))
            } else said(r)
        }
    }

    @Test fun phoneStepsInForARefusedModelOnlyWhereThereIsNoTranscript() = runBlocking {
        chooseModelThatIsRefused()
        library.asTranscripts.save(transcript("mid", Speaker.OTHER))
        add("mid", Engine.GEMINI)
        add("old", Engine.GEMINI)
        assertEquals(fine, runner.run(backlog = true))
        assertEquals("the old transcript stays", Speaker.OTHER, library.asTranscripts.get("mid")!!.turns[0].speaker)
        assertEquals(TranscriptionFailure.GEMINI_MODEL, runner.state.value.failures["mid"])
        assertEquals(TranscriptionFailure.GEMINI_MODEL, runner.state.value.failures["old"])
        assertEquals(DONE, library.status("old"))
        assertEquals(DONE, library.status("new"))
        assertEquals("nothing waits for a model that will not come back", 0, queue.size())
        assertEquals(1, plans.count { Engine.GEMINI in it })
        // Known beforehand, it ends at once and says why.
        add("mid", Engine.GEMINI)
        val before = served.size
        assertEquals(fine, runner.run(backlog = false))
        assertEquals(before, served.size)
        assertEquals(TranscriptionFailure.GEMINI_MODEL, runner.state.value.failures["mid"])
        assertEquals(DONE, library.status("mid"))
    }

    @Test fun withoutAnyOtherEngineCallsWaitForAnotherChoice() = runBlocking {
        chooseModelThatIsRefused()
        engines.ready = false
        add("mid", null, Priority.NEW_CALL)
        repeat(4) { assertEquals(fine, runner.run(backlog = true)) }
        assertEquals("only the first is sent", 1, served.size)
        assertEquals(WaitingFor.MODEL, runner.state.value.waitingFor)
        assertTrue(library.rows.value.values.none { it.transcriptStatus == FAILED })
        settings.update { it.copy(geminiModel = null) }
        runner.run(backlog = true)
        assertTrue(library.rows.value.values.all { it.transcriptStatus == DONE })
    }

    @Test fun turningGeminiOffIsSeenDuringTheCall() = runBlocking {
        keySet = true
        settings.update { it.copy(geminiEnabled = true) }
        work = { r, _, _ ->
            assertTrue(consent.mayAsk(false))
            settings.update { it.copy(geminiEnabled = false) }
            assertFalse(consent.mayAsk(false))
            said(r)
        }
        add("mid", null)
        runner.run(backlog = false)
        assertEquals(DONE, library.status("mid"))
    }

    private val plans = mutableListOf<List<Engine>>()

    /** Gemini is on, and [id] is only in Drive. */
    private suspend fun onlyInDrive(id: String) {
        keySet = true
        settings.update { it.copy(geminiEnabled = true) }
        library.rows.value += id to recording(id, library.rows.value.getValue(id).startedAt, local = false)
        work = { r, plan, _ -> plans += plan; said(r) }
    }

    @Test fun unaskedCallsFromDriveAreTranscribedOnThePhone() = runBlocking {
        onlyInDrive("mid")
        // Gemini being out of quota is of no concern to them.
        blocked = NOW + Duration.ofHours(5)
        for (priority in listOf(Priority.NEW_CALL, Priority.BULK, null)) {
            library.setTranscriptStatus("mid", NONE)
            if (priority != null) add("mid", null, priority)
            assertEquals(fine, runner.run(backlog = priority == null))
            assertEquals(DONE, library.status("mid"))
        }
        assertTrue(plans.all { it == listOf(Engine.ON_DEVICE) })
        assertTrue(runner.state.value.failures.isEmpty())
    }

    @Test fun withTheSettingUnaskedCallsFromDriveGoToGemini() = runBlocking {
        onlyInDrive("mid")
        settings.update { it.copy(geminiFromDrive = true) }
        add("mid", null, Priority.NEW_CALL)
        // Turned off again while it waits.
        blocked = NOW + Duration.ofHours(5)
        engines.ready = false
        assertEquals(PassEnd(quotaAt = blocked), runner.run(backlog = false))
        settings.update { it.copy(geminiFromDrive = false) }
        assertEquals(fine, runner.run(backlog = false))
        assertEquals(WaitingFor.MODEL, runner.state.value.waitingFor)
        assertTrue(plans.isEmpty())
        settings.update { it.copy(geminiFromDrive = true) }
        blocked = null
        runner.run(backlog = false)
        assertEquals(listOf(listOf(Engine.GEMINI)), plans)
        assertTrue(consent.mayAsk(true))
        settings.update { it.copy(geminiFromDrive = false) }
        assertFalse(consent.mayAsk(true))
        assertTrue(consent.mayAsk(false))
    }

    @Test fun callsFromDriveDoNotHoldUpThoseOnThePhone() = runBlocking {
        onlyInDrive("new")
        engines.ready = false
        assertEquals(fine, runner.run(backlog = true))
        assertEquals(listOf("mid", "old"), served)
        assertEquals(WaitingFor.MODEL, runner.state.value.waitingFor)
        assertEquals(1, runner.state.value.queued)
    }

    @Test fun callsThatAreNotForGeminiDoNotHoldUpThoseThatAre() = runBlocking {
        keySet = true
        library.rows.value += "mid" to recording("mid", NOW - Duration.ofDays(1), number = "052")
        settings.update { it.copy(geminiEnabled = true, geminiRule = GeminiRule(people = setOf("052"))) }
        val plans = mutableMapOf<String, List<Engine>>()
        work = { r, engines, _ -> plans[r.id] = engines; said(r) }
        engines.ready = false
        assertEquals(fine, runner.run(backlog = true))
        assertEquals(mapOf("mid" to listOf(Engine.GEMINI)), plans)
        assertEquals(WaitingFor.MODEL to 2, runner.state.value.run { waitingFor to queued })
        engines.ready = true
        runner.run(backlog = true)
        assertEquals(listOf(Engine.ON_DEVICE), plans["new"])
        assertEquals(listOf(Engine.ON_DEVICE), plans["old"])
    }

    @Test fun byHandGeminiFromDriveNeedsNoSetting() = runBlocking {
        onlyInDrive("mid")
        settings.update { it.copy(geminiEnabled = false) }
        library.asTranscripts.save(transcript("mid", Speaker.OTHER))
        queue.add("mid", Engine.GEMINI, Priority.BY_HAND, DONE, fromDrive = true)
        assertEquals(fine, runner.run(backlog = false))
        assertEquals(listOf(listOf(Engine.GEMINI)), plans)
        assertTrue(consent.mayAsk(true))
    }

    @Test fun consentForAFileOnThePhoneIsNotConsentForDrive() = runBlocking {
        onlyInDrive("mid")
        // Asked for while it was still on the phone.
        library.asTranscripts.save(transcript("mid", Speaker.OTHER))
        add("mid", Engine.GEMINI)
        assertEquals(fine, runner.run(backlog = false))
        assertTrue(served.isEmpty())
        assertEquals(DONE, library.status("mid"))
        assertEquals(0, queue.size())
        assertEquals(TranscriptionFailure.GEMINI_OTHER, runner.state.value.failures["mid"])
        // Without a transcript the phone makes one, and the request does not linger.
        library.setTranscriptStatus("mid", NONE)
        add("mid", Engine.GEMINI)
        assertEquals(fine, runner.run(backlog = false))
        assertEquals(listOf(listOf(Engine.ON_DEVICE)), plans)
        assertEquals(0, queue.size())
    }

    @Test fun fileThatIsGoneAgainstTheLibrarysWordIsNotFetchedTwice() = runBlocking {
        keySet = true
        engines.ready = false
        settings.update { it.copy(geminiEnabled = true) }
        work = { _, _, _ -> assertFalse(consent.mayAsk(true)); throw gemini(GeminiException.Kind.NOT_ALLOWED) }
        add("mid", null, Priority.NEW_CALL)
        repeat(3) { runner.run(backlog = false) }
        assertEquals(1, served.size)
        assertEquals(WaitingFor.MODEL, runner.state.value.waitingFor)
        assertTrue(runner.state.value.failures.isEmpty())
        // The same for Gemini by hand, which ends at once and leaves the old transcript.
        library.asTranscripts.save(transcript("old", Speaker.OTHER))
        add("old", Engine.GEMINI)
        runner.run(backlog = false)
        assertEquals(2, served.size)
        assertEquals(DONE, library.status("old"))
        assertFalse(queue.contains("old"))
    }

    @Test fun aGrownRecordingIsNotDoneBecauseOfItsOldTranscript() = runBlocking {
        library.asTranscripts.save(transcript("mid", Speaker.OTHER))
        library.setTranscriptStatus("mid", NONE)
        val started = CompletableDeferred<Unit>()
        work = { _, plan, _ -> assertEquals(listOf(Engine.ON_DEVICE), plan); started.complete(Unit); awaitCancellation() }
        add("mid", null)
        val job = launch(Dispatchers.Default) { runner.run(backlog = false) }
        started.await()
        // Cancelled by the user: the request is gone.
        queue.clear()
        job.cancelAndJoin()
        assertEquals(NONE, library.status("mid"))
    }

    @Test fun aStatusThatCannotBeWrittenIsWrittenLater() = runBlocking {
        work = { r, _, _ -> library.statusFailures = 1; if (r.id == "new") throw UnreachableAudio(IOException()) else said(r) }
        add("new", null)
        runner.run(backlog = false)
        assertEquals(QUEUED, library.status("new"))
        library.statusFailures = 1
        runner.setStatus("new", NONE)
        assertEquals(QUEUED, library.status("new"))
        queue.clear()
        runner.run(backlog = false)
        assertEquals(NONE, library.status("new"))
    }

    @Test fun swapDuringTranscriptionWinsOverItsResult() = runBlocking {
        library.asTranscripts.save(transcript("mid", Speaker.ME, Speaker.OTHER))
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        work = { r, _, _ ->
            val told = voices.get(r.id)?.swapped == true
            if (started.complete(Unit)) withContext(NonCancellable) { finish.await() }
            Transcribed(transcript(r.id, if (told) Speaker.OTHER else Speaker.ME), null)
        }
        add("mid", Engine.ON_DEVICE)
        val run = async(Dispatchers.Default) { runner.run(backlog = false) }
        started.await()
        runner.swapSpeakers("mid")
        assertEquals(listOf(Speaker.OTHER, Speaker.ME), library.transcripts.value.getValue("mid").turns.map { it.speaker })
        finish.complete(Unit)
        run.await()
        assertEquals(listOf(Speaker.OTHER), library.transcripts.value.getValue("mid").turns.map { it.speaker })
        assertEquals(2, served.size)
    }

    @Test fun workCanBeStoppedFromItsVeryStart() = runBlocking {
        // Runs what is started at once, before whoever started it goes on.
        val atOnce = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()
        }
        var known = false
        work = { r, _, _ -> known = runner.busy; said(r) }
        add("mid", null)
        withContext(atOnce) { runner.run(backlog = false) }
        assertEquals(listOf("mid"), served)
        assertTrue("a correction by the user would not find the work to stop", known)
    }

    @Test fun namingOneCallNamesTheOthers() = runBlocking {
        val r = Noise(1)
        val me = r.vector()
        for ((id, first) in listOf("old" to r.vector(), "mid" to me)) {
            val second = if (first === me) r.vector() else me
            voices.save(CallVoices(id, separate = false, first, second, named = false, learned = false))
            library.asTranscripts.save(transcript(id, Speaker.VOICE_1, Speaker.VOICE_2))
        }
        runner.identifyMe("old", Speaker.VOICE_2)
        assertEquals(listOf(Speaker.OTHER, Speaker.ME), library.transcripts.value.getValue("old").turns.map { it.speaker })
        assertEquals(listOf(Speaker.ME, Speaker.OTHER), library.transcripts.value.getValue("mid").turns.map { it.speaker })
        assertTrue(voices.get("old")!!.confirmed)
    }

    @Test fun stateSaysWhatIsWaitedFor() = runBlocking {
        runner.refresh()
        assertEquals(TranscriptionState(queued = 3, waitingFor = WaitingFor.CHARGING), runner.state.value)
        engines.ready = false
        add("mid", null)
        runner.run(backlog = false)
        assertEquals(TranscriptionState(queued = 1, waitingFor = WaitingFor.MODEL), runner.state.value)
        engines.ready = true
        work = { r, _, _ -> assertEquals(0, runner.state.value.queued); assertNull(runner.state.value.waitingFor); said(r) }
        runner.run(backlog = false)
        assertEquals(DONE, library.status("mid"))
    }

    private suspend fun edit(id: String, text: String, startMs: Long = 0) {
        val now = library.transcripts.value.getValue(id).turns.first { it.startMs == startMs }.text
        library.asTranscripts.editTurn(id, startMs, now, text)
    }

    private fun text(id: String) = library.transcripts.value.getValue(id).turns.first().text

    /** As the button does it. */
    private fun ask(id: String, engine: Engine? = null) =
        queue.add(id, engine, Priority.BY_HAND, library.status(id), library.transcripts.value[id].edits())

    @Test fun backlogLeavesAnEditedCallAlone() = runBlocking {
        library.asTranscripts.save(transcript("mid", Speaker.OTHER))
        edit("mid", "by hand")
        // The recording has grown.
        library.setTranscriptStatus("mid", NONE)
        assertEquals(fine, runner.run(backlog = true))
        assertEquals(listOf("new", "old"), served)
        assertEquals("by hand", text("mid"))
        assertEquals(NONE, library.status("mid"))
        assertEquals(TranscriptionState(), runner.state.value)
    }

    @Test fun editDuringUnaskedWorkWins() = runBlocking {
        library.asTranscripts.save(transcript("mid", Speaker.OTHER))
        library.setTranscriptStatus("mid", NONE)
        work = { r, _, _ -> if (r.id == "mid") edit("mid", "by hand"); said(r, CallVoices(r.id, true, Noise(1).vector(), null, named = true, learned = true)) }
        for (priority in listOf(null, Priority.NEW_CALL, Priority.BULK)) {
            if (priority != null) add("mid", null, priority)
            assertEquals(fine, runner.run(backlog = priority == null))
            assertEquals("by hand", text("mid"))
            assertEquals(NONE, library.status("mid"))
            assertEquals(0, queue.size())
            assertNull(voices.get("mid"))
        }
        assertEquals(1, served.count { it == "mid" })
        assertTrue(runner.state.value.failures.isEmpty())
    }

    /** As the restore from Drive does it. */
    private suspend fun restore(id: String, corrected: Boolean) {
        val from = transcript(id, Speaker.OTHER, engine = Engine.GEMINI).let { t ->
            t.copy(turns = t.turns.map { it.copy(text = "from Drive", original = "heard".takeIf { corrected }) }, createdAt = NOW - Duration.ofDays(9))
        }
        assertTrue(library.asTranscripts.restore(library.rows.value.getValue(id), from, library.transcripts.value[id]))
    }

    @Test fun whatWasRestoredWhileItWaitedIsNotTranscribed() = runBlocking {
        for (priority in Priority.entries) for (corrected in listOf(true, false)) {
            library.transcripts.value = emptyMap()
            library.setTranscriptStatus("mid", NONE)
            add("mid", null, priority)
            library.setTranscriptStatus("mid", QUEUED)
            restore("mid", corrected)
            assertEquals(fine, runner.run(backlog = false))
            assertEquals("from Drive", text("mid"))
            assertEquals(DONE, library.status("mid"))
            assertEquals(0, queue.size())
        }
        assertTrue(served.isEmpty())
    }

    @Test fun whatWasRestoredDuringTheWorkWins() = runBlocking {
        val ends: List<suspend (Recording) -> Transcribed> = listOf(
            { said(it) }, { throw UnreachableAudio(IOException()) }, { throw UnreadableAudio(IOException()) }, { throw IOException() },
        )
        for (end in ends) for (corrected in listOf(true, false)) for (backlog in listOf(true, false)) {
            library.transcripts.value = emptyMap()
            for (id in listOf("new", "old")) library.setTranscriptStatus(id, DONE)
            library.setTranscriptStatus("mid", NONE)
            if (!backlog) add("mid")
            work = { r, _, _ -> restore(r.id, corrected); end(r) }
            served.clear()
            assertEquals(fine, runner.run(backlog))
            assertEquals("once, and not over and over", listOf("mid"), served)
            assertEquals("from Drive", text("mid"))
            assertEquals(DONE, library.status("mid"))
            assertEquals(0, queue.size())
        }
    }

    @Test fun askingByHandReplacesTheEditsMadeBefore() = runBlocking {
        library.asTranscripts.save(transcript("mid", Speaker.OTHER))
        edit("mid", "by hand")
        ask("mid")
        // Naming the speakers in between is not an edit of the text.
        library.asTranscripts.relabel("mid", mapOf(Speaker.OTHER to Speaker.ME))
        runner.run(backlog = false)
        assertEquals("t0", text("mid"))
        assertFalse(library.transcripts.value.getValue("mid").edited)
    }

    @Test fun editAfterAskingByHandWins() = runBlocking {
        library.asTranscripts.save(transcript("mid", Speaker.OTHER, Speaker.ME))
        edit("mid", "first")
        ask("mid")
        // Before it was served.
        edit("mid", "second", startMs = 1000)
        runner.run(backlog = false)
        assertTrue(served.isEmpty())
        // While it is being served.
        ask("mid")
        work = { r, _, _ -> edit("mid", "third"); said(r) }
        runner.run(backlog = false)
        assertEquals(1, served.size)
        assertEquals("third", text("mid"))
        assertEquals(DONE, library.status("mid"))
        assertEquals(0, queue.size())
    }

    @Test fun askingAgainTakesInLaterEdits() = runBlocking {
        library.asTranscripts.save(transcript("mid", Speaker.OTHER))
        edit("mid", "first")
        ask("mid")
        edit("mid", "second")
        ask("mid")
        runner.run(backlog = false)
        assertEquals("t0", text("mid"))
    }

    @Test fun geminiThatComesLateDoesNotReplaceEditsMadeMeanwhile() = runBlocking {
        keySet = true
        library.asTranscripts.save(transcript("mid", Speaker.OTHER))
        library.setTranscriptStatus("mid", NONE)
        edit("mid", "by hand")
        ask("mid", Engine.GEMINI)
        blocked = NOW + Duration.ofHours(5)
        runner.run(backlog = false)
        assertEquals("t0", text("mid"))
        // The very same words as before, but they correct the new transcript.
        edit("mid", "by hand")
        blocked = null
        assertEquals(fine, runner.run(backlog = false))
        assertEquals(1, served.size)
        assertEquals("by hand", text("mid"))
        assertEquals(0, queue.size())
    }

    @Test fun namingSpeakersKeepsTextAndOriginals() = runBlocking {
        val r = Noise(1)
        val me = r.vector()
        for (id in listOf("old", "mid")) {
            library.asTranscripts.save(transcript(id, Speaker.VOICE_1, Speaker.VOICE_2))
            edit(id, "by hand")
            voices.save(CallVoices(id, separate = false, me, r.vector(), named = false, learned = false))
        }
        runner.identifyMe("old", Speaker.VOICE_1)
        runner.swapSpeakers("old")
        for ((id, first) in listOf("old" to Speaker.OTHER, "mid" to Speaker.ME)) {
            val turn = library.transcripts.value.getValue(id).turns.first()
            assertEquals(first, turn.speaker)
            assertEquals("by hand", turn.text)
            assertEquals("t0", turn.original)
        }
    }

    @Test fun requestsWaitForTheModels() = runBlocking {
        engines.ready = false
        add("mid", null, Priority.BY_HAND)
        assertEquals(fine, runner.run(backlog = true))
        assertTrue(served.isEmpty())
        assertEquals(1, queue.size())
        engines.ready = true
        runner.run(backlog = false)
        assertEquals(DONE, library.status("mid"))
    }

    @Test fun cloudOnlyAudioWaitsForANetwork() = runBlocking {
        library.rows.value = mapOf("far" to recording("far", local = false))
        network.online = false
        network.unmetered = false
        assertEquals(PassEnd(network = NetworkType.UNMETERED), runner.run(backlog = true))
        add("far", null, Priority.NEW_CALL)
        assertEquals(PassEnd(network = NetworkType.UNMETERED), runner.run(backlog = false))
        add("far", null, Priority.BY_HAND)
        assertEquals(PassEnd(network = NetworkType.CONNECTED), runner.run(backlog = false))
        assertEquals(WaitingFor.NETWORK, runner.state.value.waitingFor)
        assertTrue(served.isEmpty())
        network.online = true
        runner.run(backlog = false)
        assertEquals(listOf("far"), served)
    }

    @Test fun stoppedWorkGoesBackInTheQueueAndDoesNotCount() = runBlocking {
        val started = CompletableDeferred<Unit>()
        work = { _, _, scratch -> scratch.put("a", ByteArray(1)); started.complete(Unit); awaitCancellation() }
        add("mid", null, Priority.NEW_CALL)
        val job = launch(Dispatchers.Default) { runner.run(backlog = false) }
        started.await()
        assertEquals(RUNNING, library.status("mid"))
        assertEquals("mid", runner.state.value.current?.recordingId)
        job.cancelAndJoin()
        assertEquals(QUEUED, library.status("mid"))
        assertEquals(0, queue.attempts("mid"))
        assertNull(runner.state.value.current)
        assertEquals(1, engines.releases)

        work = { r, _, scratch -> assertNotNull(scratch.get("a")); said(r) }
        runner.run(backlog = false)
        assertEquals(DONE, library.status("mid"))
        assertFalse(parts.walk().any { it.isFile })
    }

    @Test fun workStoppedWhileItsStartIsBeingShownIsNotLeftAsRunning() = runBlocking {
        val started = CompletableDeferred<Unit>()
        work = { _, _, _ -> started.complete(Unit); awaitCancellation() }
        // On this one thread, the first to read them once a call is picked is the runner, about to show what is going on.
        var first = true
        settings.beforeRead = { if (runner.busy && first) { first = false; awaitCancellation() } }
        add("mid", null, Priority.NEW_CALL)
        val job = launch { runner.run(backlog = false) }
        started.await()
        assertFalse(first)
        assertEquals("mid", runner.state.value.current?.recordingId)
        job.cancelAndJoin()
        assertNull(runner.state.value.current)
        assertFalse(runner.busy)
        assertEquals(1, runner.state.value.queued)
        assertEquals(QUEUED, library.status("mid"))
        assertEquals(0, queue.attempts("mid"))
    }

    @Test fun networkErrorOfACancelledCallIsNotAFailure() = runBlocking {
        val started = CompletableDeferred<Unit>()
        work = { _, _, _ -> started.complete(Unit); try { awaitCancellation() } catch (_: Exception) { throw IOException("closed") } }
        add("mid", null, Priority.NEW_CALL)
        val job = launch(Dispatchers.Default) { runner.run(backlog = false) }
        started.await()
        job.cancelAndJoin()
        assertEquals(QUEUED, library.status("mid"))
        assertEquals(0, queue.attempts("mid"))
    }

    @Test fun byHandInterruptsTheBacklog() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var first = true
        work = { r, _, _ -> if (first) { first = false; started.complete(Unit); awaitCancellation() } else said(r) }
        val run = async(Dispatchers.Default) { runner.run(backlog = true) }
        started.await()
        add("old", null, Priority.BY_HAND)
        runner.makeWay()
        assertEquals(fine, run.await())
        assertEquals(listOf("new", "old", "new", "mid"), served)
    }

    @Test fun aloneInterruptsAndThenWorkGoesOn() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var first = true
        work = { r, _, _ -> if (first) { first = false; started.complete(Unit); awaitCancellation() } else said(r) }
        val run = async(Dispatchers.Default) { runner.run(backlog = true) }
        started.await()
        val servedThen = runner.alone { served.size }
        assertEquals(1, servedThen)
        run.await()
        assertEquals(DONE, library.status("old"))
    }

    @Test fun askingAgainForTheOtherEngineWhileRunningIsKept() = runBlocking {
        keySet = true
        work = { r, plan, _ ->
            plans += plan
            if (plans.size == 1) add("mid", Engine.GEMINI, Priority.BY_HAND)
            said(r)
        }
        add("mid", Engine.ON_DEVICE, Priority.BY_HAND)
        add("mid", Engine.ON_DEVICE, Priority.BY_HAND)
        runner.run(backlog = false)
        assertEquals(listOf(listOf(Engine.ON_DEVICE), listOf(Engine.GEMINI)), plans)
    }

    @Test fun interruptedByACrashIsQueuedAgain() = runBlocking {
        library.setTranscriptStatus("mid", RUNNING)
        runner.prepare()
        assertEquals(QUEUED, library.status("mid"))
        library.setTranscriptStatus("old", RUNNING)
        runner.prepare()
        assertEquals(RUNNING, library.status("old"))
    }

    @Test fun learningTheOwnerNamesEarlierCalls() = runBlocking {
        val r = Noise(1)
        val me = r.vector()
        val them = r.vector()
        library.asTranscripts.save(transcript("old", Speaker.VOICE_1))
        voices.save(CallVoices("old", false, me, them, named = false, learned = false))
        work = { rec, _, _ -> said(rec, CallVoices(rec.id, true, me, null, named = true, learned = true)) }
        add("new", null, Priority.NEW_CALL)
        runner.run(backlog = false)
        assertEquals(Speaker.ME, library.transcripts.value.getValue("old").turns.single().speaker)
    }

    @Test fun voicesAreNotKeptWhenRecognitionIsOff() = runBlocking {
        work = { rec, _, _ ->
            settings.update { Settings(voiceRecognition = false) }
            said(rec, CallVoices(rec.id, true, Noise(1).vector(), null, named = true, learned = true))
        }
        add("new", null, Priority.NEW_CALL)
        runner.run(backlog = false)
        assertNull(voices.get("new"))
        assertEquals(DONE, library.status("new"))
    }
}
