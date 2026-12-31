package app.parley.speech

import android.annotation.SuppressLint
import android.content.Context
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import app.parley.core.CallLanguages
import app.parley.core.GeminiKeyCheck
import app.parley.core.GeminiModel
import app.parley.core.GeminiModels
import app.parley.core.Engine
import app.parley.core.ModelFile
import app.parley.core.ModelState
import app.parley.core.Speaker
import app.parley.core.TranscribeWhen
import app.parley.core.TranscriptStatus
import app.parley.speech.gemini.GeminiCatalogue
import app.parley.speech.gemini.GeminiEngine
import app.parley.speech.gemini.GeminiKeyStore
import app.parley.speech.gemini.GeminiQuota
import app.parley.speech.gemini.SecretBox
import app.parley.speech.models.ModelStore
import app.parley.speech.voice.VoiceBook
import app.parley.speech.work.ModelDownloadWorker
import app.parley.speech.work.RequestQueue
import app.parley.speech.work.ScratchStore
import app.parley.speech.work.SherpaEngines
import app.parley.speech.work.SpeechWork
import app.parley.speech.work.TranscriptionRunner
import app.parley.speech.work.requestsWork
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.io.RandomAccessFile
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** The module as the app builds it, on WorkManager's test implementation. There are no models, so requests stay waiting. */
@RunWith(RobolectricTestRunner::class)
class ControllerTest {
    private val app = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val settings = FakeSettings()
    private val library = FakeLibrary(
        recording("today", Instant.now()), recording("old", Instant.now() - Duration.ofDays(9)),
        recording("failed").copy(transcriptStatus = TranscriptStatus.FAILED),
    )
    private val module by lazy { SpeechModule(app, library, library.asTranscripts, settings, FakeAudio(), scope) }
    private val controller get() = module.controller

    @Before fun workManager() = WorkManagerTestInitHelper.initializeTestWorkManager(
        app, Configuration.Builder().setExecutor(SynchronousExecutor()).setWorkerFactory(module.workerFactory).build(),
    )

    @After fun stop() = scope.cancel()

    private fun works(name: String) = WorkManager.getInstance(app).getWorkInfosForUniqueWork(name).get()
    private fun waiting(name: String) = works(name).filter { !it.state.isFinished }

    private fun eventually(what: () -> Boolean) = runBlocking { withTimeout(10_000) { while (!what()) delay(10) } }

    @Test fun newCallsStartAtOnceAndTheRestWaitsForCharging() = runBlocking {
        controller.queueWaiting()
        assertEquals(TranscriptStatus.QUEUED, library.status("today"))
        assertEquals(TranscriptStatus.NONE, library.status("old"))
        assertEquals(1, works(SpeechWork.REQUESTS).size)
        assertTrue(waiting(SpeechWork.BACKLOG).single().constraints.requiresCharging())
        assertEquals(1, controller.state.value.queued)
    }

    @Test fun manualLeavesNewCallsAlone() = runBlocking {
        controller.queueWaiting()
        settings.update { it.copy(transcribeWhen = TranscribeWhen.MANUAL) }
        controller.reschedule()
        assertEquals(TranscriptStatus.NONE, library.status("today"))
        assertTrue(waiting(SpeechWork.BACKLOG).isEmpty())
        controller.queueWaiting()
        assertEquals(0, controller.state.value.queued)
    }

    @Test fun aGrownRecordingIsQueuedDespiteItsOldTranscript() = runBlocking {
        library.asTranscripts.save(transcript("today", Speaker.ME))
        library.setTranscriptStatus("today", TranscriptStatus.NONE)
        controller.queueWaiting()
        assertEquals(TranscriptStatus.QUEUED, library.status("today"))
        assertTrue(works(SpeechWork.REQUESTS).isNotEmpty())
    }

    @Test fun whatWasCancelledIsNotQueuedAgainByTheNextScan() {
        runBlocking { controller.queueWaiting() }
        controller.cancelAll()
        eventually { library.status("today") == TranscriptStatus.NONE && waiting(SpeechWork.BACKLOG).any { it.initialDelayMillis > 0 } }
        runBlocking { controller.queueWaiting() }
        assertEquals(TranscriptStatus.NONE, library.status("today"))
    }

    @Test fun lostWorkIsStartedAgain() = runBlocking {
        controller.queueWaiting()
        WorkManager.getInstance(app).cancelUniqueWork(SpeechWork.REQUESTS).result.get()
        controller.queueWaiting()
        assertTrue(works(SpeechWork.REQUESTS).any { it.state != WorkInfo.State.CANCELLED })
    }

    @Test fun aNewCallLeftHalfWayWithoutARequestDoesNotWaitForCharging() = runBlocking {
        // The backlog had picked it before it was queued, and then the process died.
        library.setTranscriptStatus("today", TranscriptStatus.RUNNING)
        module.start()
        eventually { works(SpeechWork.REQUESTS).isNotEmpty() }
        assertEquals(TranscriptStatus.QUEUED, library.status("today"))
    }

    @Test fun aDownloadThatIsInterruptedOftenIsNotAbandoned() = runBlocking {
        val server = MockWebServer().apply { start() }
        val models = ModelStore(File(app.filesDir, "models"), OkHttpClient(), listOf(ModelFile("one", server.url("/one").toString(), 10, "")))
        server.enqueue(MockResponse(code = 503))
        val worker = TestListenableWorkerBuilder<ModelDownloadWorker>(app).setRunAttemptCount(5).setWorkerFactory(object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters) =
                ModelDownloadWorker(appContext, workerParameters, models) { }
        }).build()
        assertEquals(ListenableWorker.Result.retry(), worker.doWork())
        assertEquals("and the user is told", ModelState.Failed(ModelStore.NO_NETWORK), models.state.value)
        server.close()
    }

    @Test fun aPassThatMissedTheNetworkComesBackWithIt() {
        val work = SpeechWork { WorkManager.getInstance(app) }
        work.startLater(backlog = true, NetworkType.UNMETERED, Duration.ZERO, self = false)
        val later = waiting(SpeechWork.BACKLOG_LATER).single()
        assertEquals(NetworkType.UNMETERED, later.constraints.requiredNetworkType)
        assertTrue(later.constraints.requiresCharging())
        work.startLater(backlog = false, null, Duration.ofHours(5), self = false)
        assertEquals(Duration.ofHours(5).toMillis(), waiting(SpeechWork.REQUESTS_LATER).single().initialDelayMillis)
    }

    @Test fun failuresInTheBackgroundDoNotCrashTheApp() {
        val escaped = CopyOnWriteArrayList<Throwable>()
        val usual = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> escaped += e }
        try {
            // Not one of the two voices.
            controller.identifyMe("today", Speaker.ME)
            controller.swapSpeakers("today")
            eventually { VoiceBook(SpeechDb(app, File(app.noBackupFilesDir, "speech/speech.db")), library).get("today") != null }
            assertTrue(escaped.isEmpty())
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(usual)
        }
    }

    @SuppressLint("RestrictedApi")
    @Test fun onlyWhatSomebodyWaitsForIsExpedited() {
        assertTrue(requestsWork(soon = true).workSpec.expedited)
        assertFalse(requestsWork(soon = false).workSpec.expedited)
    }

    @Test fun keyIsNotStoredForSomeoneWhoLeft() = runBlocking {
        val server = MockWebServer().apply { start() }
        val home = File(app.filesDir, "key-test").apply { mkdirs() }
        val key = GeminiKeyStore(File(home, "key"), object : SecretBox {
            override fun seal(plain: ByteArray) = plain
            override fun open(sealed: ByteArray) = sealed
        })
        val db = SpeechDb(app, File(home, "db"))
        val quota = GeminiQuota(File(home, "quota"))
        val catalogue = GeminiCatalogue(File(home, "gemini-models"))
        val gemini = GeminiEngine(OkHttpClient(), quota, catalogue, server.url("/").toString().trimEnd('/'))
        val voices = VoiceBook(db, library)
        val queue = RequestQueue(db)
        val scratch = ScratchStore(File(home, "parts"))
        val runner = TranscriptionRunner(
            library, library.asTranscripts, settings, queue, { _, _, _, _, _, _, _ -> error("unused") }, FakeEngines(), { false },
            gemini::blockedUntil, voices, scratch, FakeNetwork(),
        )
        val controller = SpeechController(
            library, library.asTranscripts, settings, queue, runner, SpeechWork { WorkManager.getInstance(app) }, ModelStore(File(home, "models"), OkHttpClient(), CallLanguages.files(setOf("he"))),
            voices, scratch, gemini, key, quota, catalogue, scope,
        )
        server.enqueue(MockResponse.Builder().headersDelay(1, TimeUnit.SECONDS).build())
        val leaving = launch(Dispatchers.Default) { controller.setGeminiKey("secret") }
        withContext(Dispatchers.IO) { server.takeRequest() }
        leaving.cancelAndJoin()
        assertFalse(controller.geminiKeySet.value)

        server.enqueue(MockResponse())
        assertEquals(GeminiKeyCheck.VALID, controller.setGeminiKey(" secret "))
        assertEquals("secret", key.read())

        val list = """{"models":[{"name":"models/gemini-9-pro","displayName":"Nine","supportedGenerationMethods":["generateContent"]}]}"""
        server.enqueue(MockResponse.Builder().body(list).build())
        assertTrue(controller.refreshGeminiModels())
        assertEquals(listOf(GeminiModel("gemini-9-pro", "Nine")), controller.geminiModels.value.listed)
        // Asked at most once a day.
        assertTrue(controller.refreshGeminiModels())
        assertEquals(3, server.requestCount)
        controller.clearGeminiKey()
        assertEquals(GeminiModels(), controller.geminiModels.value)
        assertFalse("nothing is sent without a key", controller.refreshGeminiModels())
        assertEquals(3, server.requestCount)
        server.close()
        db.close()
    }

    @Test fun editedCallsAreNeverQueuedByThemselves() = runBlocking {
        for (id in listOf("today", "failed")) {
            library.asTranscripts.save(transcript(id, Speaker.ME))
            library.asTranscripts.editTurn(id, 0, "t0", "by hand")
        }
        library.setTranscriptStatus("today", TranscriptStatus.NONE)
        library.setTranscriptStatus("failed", TranscriptStatus.FAILED)
        controller.queueWaiting()
        assertEquals(TranscriptStatus.NONE, library.status("today"))
        assertTrue(works(SpeechWork.REQUESTS).isEmpty())
        // Only the old call waits for charging.
        assertEquals(1, controller.state.value.queued)

        controller.transcribeAllMissing()
        eventually { library.status("old") == TranscriptStatus.QUEUED && works(SpeechWork.REQUESTS).isNotEmpty() }
        assertEquals(TranscriptStatus.NONE, library.status("today"))
        assertEquals(TranscriptStatus.FAILED, library.status("failed"))
        // Asked for by hand it is queued.
        controller.transcribe("today")
        eventually { library.status("today") == TranscriptStatus.QUEUED }
    }

    @Test fun geminiByHandCarriesTheConsentForDrive() {
        library.rows.value += "old" to recording("old", local = false)
        controller.transcribe("old", Engine.GEMINI)
        controller.transcribe("today", Engine.GEMINI)
        // The second connection only after the first has made the database.
        eventually { controller.state.value.queued == 2 }
        val queue = RequestQueue(SpeechDb(app, File(app.noBackupFilesDir, "speech/speech.db")))
        assertEquals(mapOf("old" to true, "today" to false), queue.all().associate { it.recordingId to it.fromDrive })
    }

    @Test fun allMissingIncludesFailedOnesAndCanBeCancelled() {
        controller.transcribeAllMissing()
        eventually { controller.state.value.queued == 3 && works(SpeechWork.REQUESTS).isNotEmpty() }
        assertTrue(library.rows.value.values.all { it.transcriptStatus == TranscriptStatus.QUEUED })
        controller.cancelAll()
        eventually { works(SpeechWork.BACKLOG).any { it.state == WorkInfo.State.ENQUEUED } }
        // Each has the status it had before.
        assertEquals(TranscriptStatus.NONE, library.status("today"))
        assertEquals(TranscriptStatus.FAILED, library.status("failed"))
    }

    @Test fun downloadRespectsMeteredNetworks() {
        assertEquals(ModelState.Missing, controller.models.value)
        controller.downloadModels(allowMetered = false)
        assertTrue(controller.models.value is ModelState.Downloading)
        assertEquals(NetworkType.UNMETERED, waiting(SpeechWork.DOWNLOAD).single().constraints.requiredNetworkType)
        controller.downloadModels(allowMetered = true)
        assertEquals(NetworkType.CONNECTED, waiting(SpeechWork.DOWNLOAD).single().constraints.requiredNetworkType)
        controller.cancelModelDownload()
        eventually { controller.models.value == ModelState.Missing }
        assertTrue(waiting(SpeechWork.DOWNLOAD).isEmpty())
    }

    @Test fun waitingDownloadIsShownAfterARestart() {
        controller.downloadModels(allowMetered = false)
        val next = SpeechModule(app, library, library.asTranscripts, settings, FakeAudio(), scope)
        assertEquals(ModelState.Missing, next.controller.models.value)
        next.start()
        eventually { next.controller.models.value is ModelState.Downloading }
    }

    /** Files of the right size, which is what counts until they are used. */
    private fun put(vararg languages: String) = CallLanguages.files(languages.toSet()).forEach { file ->
        File(app.noBackupFilesDir, "speech/models/${file.path}").apply { parentFile!!.mkdirs() }.let { RandomAccessFile(it, "rw").use { f -> f.setLength(file.bytes) } }
    }

    private fun onPhone() = File(app.noBackupFilesDir, "speech/models").walk().filter { it.isFile }.map { it.name }.toList().size

    @Test fun whoeverHasTheHebrewModelNeedsNothingNew() {
        put("he")
        val module = SpeechModule(app, library, library.asTranscripts, settings, FakeAudio(), scope)
        val controller = module.controller
        assertEquals("at once, before the settings are read", ModelState.Ready, controller.models.value)
        module.start()
        eventually { controller.modelBytesOnPhone.value == 100_598_125L }
        assertEquals(ModelState.Ready, controller.models.value)
        assertTrue(works(SpeechWork.DOWNLOAD).isEmpty())
    }

    @Test fun aLanguageMoreNeedsOnlyItsOwnModelAndOneLessTakesItAway() = runBlocking {
        put("he")
        val module = SpeechModule(app, library, library.asTranscripts, settings, FakeAudio(), scope)
        val controller = module.controller
        settings.update { it.copy(callLanguages = setOf("he", "en")) }
        controller.languagesChanged()
        assertEquals(ModelState.Missing, controller.models.value)
        assertEquals("nothing is deleted", 100_598_125L, controller.modelBytesOnPhone.value)
        controller.downloadModels(allowMetered = false)
        assertEquals(ModelState.Downloading(100_598_125, 237_088_546), controller.models.value)

        // English alone: the Hebrew model goes, the voices stay, and Hebrew is not asked for again.
        put("en")
        settings.update { it.copy(callLanguages = setOf("en")) }
        controller.languagesChanged()
        assertEquals(ModelState.Ready, controller.models.value)
        assertEquals(5, onPhone())
        assertTrue(waiting(SpeechWork.DOWNLOAD).isEmpty())

        settings.update { it.copy(callLanguages = emptySet()) }
        controller.languagesChanged()
        assertEquals("settings that cannot be read delete nothing", 5, onPhone())
    }

    @Test fun germanTakesOverEnglishAndGivesItBack() = runBlocking {
        put("en")
        val module = SpeechModule(app, library, library.asTranscripts, settings, FakeAudio(), scope)
        val controller = module.controller
        settings.update { it.copy(callLanguages = setOf("en", "de")) }
        controller.languagesChanged()
        assertEquals(ModelState.Missing, controller.models.value)
        assertEquals("only the voices are left", 1, onPhone())
        put("de")
        settings.update { it.copy(callLanguages = setOf("en")) }
        controller.languagesChanged()
        assertEquals("English needs its own model again", ModelState.Missing, controller.models.value)
        assertEquals(1, onPhone())
    }

    @Test fun aCallInEnglishUsesTheModelThatIsHere() = runBlocking {
        val german = CallLanguages.models(setOf("de"))
        val store = ModelStore(File(app.noBackupFilesDir, "engines"), OkHttpClient(), CallLanguages.files(setOf("en", "de", "he")))
        assertEquals(german, SherpaEngines(store).models(setOf("en")))
        val small = ModelStore(File(app.noBackupFilesDir, "engines"), OkHttpClient(), CallLanguages.files(setOf("en", "he")))
        assertEquals(CallLanguages.models(setOf("en")), SherpaEngines(small).models(setOf("en")))
    }
}
