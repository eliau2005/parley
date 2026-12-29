package app.parley

import android.Manifest.permission.READ_MEDIA_AUDIO
import android.app.ActivityManager
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import app.parley.activity.ActivityState
import app.parley.activity.Batch
import app.parley.background.NetworkStatus
import app.parley.call.CallRoute
import app.parley.call.CallUiState
import app.parley.call.CallViewModel
import app.parley.call.whyNotTranscribed
import app.parley.core.RecordingsFolder
import app.parley.core.ModelState
import app.parley.core.TranscribeWhen
import app.parley.core.TranscriptStatus
import app.parley.core.TranscriptionFailure
import app.parley.core.TranscriptionState
import app.parley.core.WaitingFor
import app.parley.fake.FakeAppGraph
import app.parley.fake.SampleData
import app.parley.navigation.LocalAppGraph
import app.parley.navigation.ParleyNav
import app.parley.settings.bugDetails
import app.parley.ui.theme.ParleyTheme
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import java.time.Instant

/** Whatever keeps a call from being transcribed, the app says so and offers what helps. */
@RunWith(RobolectricTestRunner::class)
class WhyNoTranscriptTest {
    @get:Rule val compose = createComposeRule()
    private val app = RuntimeEnvironment.getApplication()
    private val graph by lazy { FakeAppGraph(app, MainScope()) }

    private fun shown(id: Int) = compose.onAllNodes(hasText(app.getString(id), substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun open(waitingFor: WaitingFor?, failure: TranscriptionFailure? = null) {
        val id = "call-3.ogg"
        graph.transcription.state.value =
            TranscriptionState(queued = 1, waitingFor = waitingFor, failures = failure?.let { mapOf(id to it) }.orEmpty())
        val viewModel = CallViewModel(graph, id, SavedStateHandle())
        compose.setContent { ParleyTheme { CompositionLocalProvider(LocalAppGraph provides graph) { CallRoute(viewModel) {} } } }
        compose.waitUntil(10_000) { shown(R.string.waiting_to_transcribe) }
    }

    private fun waitAWhile() { compose.mainClock.advanceTimeBy(6_000); compose.waitForIdle() }

    @Test fun `a queued call that does not start can be started`() {
        open(waitingFor = null)
        assertFalse("work takes a moment to start", shown(R.string.transcribe_now))
        waitAWhile()
        assertTrue(shown(R.string.waiting_android))
        compose.onNodeWithText(app.getString(R.string.transcribe_now)).performClick()
        assertEquals("in the way the settings say", listOf("call-3.ogg" to null), graph.transcription.asked)
    }

    @Test fun `nothing is offered that would not help`() {
        open(WaitingFor.NETWORK)
        waitAWhile()
        assertTrue(shown(R.string.waiting_network))
        assertFalse(shown(R.string.transcribe_now))
    }

    @Test fun `without the model, what Gemini waits for is said too`() {
        graph.transcription.models.value = ModelState.Missing
        open(WaitingFor.NETWORK)
        assertTrue(shown(R.string.waiting_network))
        assertTrue(shown(R.string.model_missing))
    }

    @Test fun `a refused key is named although the call still waits`() {
        open(waitingFor = null, TranscriptionFailure.GEMINI_KEY)
        assertTrue(shown(R.string.failure_key))
    }

    @Test fun `a hotspot explains why the model waits for Wi-Fi`() {
        graph.network.status.value = NetworkStatus(online = true, metered = true)
        graph.transcription.models.value = ModelState.Downloading(0, 100)
        open(WaitingFor.MODEL)
        // Said once nothing has arrived for some seconds.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
        compose.waitForIdle()
        assertTrue(shown(R.string.model_waiting_metered))
        assertTrue(shown(R.string.use_mobile_data))
    }

    @Test fun `an untouched call says which rule it waits by`() {
        val now = Instant.now()
        val fresh = SampleData.calls.first().copy(startedAt = now - Duration.ofHours(1), transcriptStatus = TranscriptStatus.NONE)
        val old = fresh.copy(startedAt = now - Duration.ofDays(2))
        val state = CallUiState(loading = false, recording = fresh)
        assertEquals(R.string.not_transcribed_text, whyNotTranscribed(state, now))
        assertEquals(R.string.not_transcribed_older, whyNotTranscribed(state.copy(recording = old), now))
        assertEquals(R.string.not_transcribed_manual, whyNotTranscribed(state.copy(transcribeWhen = TranscribeWhen.MANUAL), now))
        assertEquals(R.string.not_transcribed_charging, whyNotTranscribed(state.copy(transcribeWhen = TranscribeWhen.WHILE_CHARGING), now))
        val noModel = state.copy(transcribeWhen = TranscribeWhen.MANUAL, activity = ActivityState(model = ModelState.Missing))
        assertEquals("the button downloads it", R.string.not_transcribed_no_model, whyNotTranscribed(noModel, now))
    }

    @Test fun `a full phone is worth a line in the library`() {
        val full = ActivityState(batch = Batch(queued = 2), waitingFor = WaitingFor.STORAGE)
        assertTrue(full.needsSpace && full.worthShowing && full.couldStart)
        assertFalse(full.copy(waitingFor = WaitingFor.CHARGING).worthShowing)
        assertFalse(full.copy(waitingFor = WaitingFor.GEMINI_QUOTA).couldStart)
    }

    @Test fun `the library says when Android stops Parley in the background`() {
        shadowOf(app).grantPermissions(READ_MEDIA_AUDIO)
        shadowOf(app.getSystemService(ActivityManager::class.java)).setBackgroundRestricted(true)
        compose.setContent { ParleyTheme { CompositionLocalProvider(LocalAppGraph provides graph) { ParleyNav() } } }
        compose.waitUntil(10_000) { shown(R.string.background_restricted) }
    }

    @Test fun `details for a bug report hold nothing about anybody`() {
        graph.settings.settings.value = graph.settings.settings.value.readingFrom(RecordingsFolder("Dana/Calls", "1a2b-3c4d"))
        val text = runBlocking { bugDetails(app, graph) }
        assertTrue(text, "Recordings folders: chosen on a memory card, usual" in text && "Dana/" !in text)
        assertTrue(text, "Speech model: Ready" in text && "DONE" in text)
        val private = SampleData.calls.flatMap { listOfNotNull(it.id, it.contactName, it.number, it.localUri, it.remote?.fileId) } +
            graph.backup.state.value.accountEmail!! + graph.transcripts.all.value.values.flatMap { t -> t.turns.map { it.text } }
        private.forEach { assertFalse(it, it in text) }
    }
}
