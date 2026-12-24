package app.parley

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import app.parley.call.CallRoute
import app.parley.call.CallViewModel
import app.parley.core.Engine
import app.parley.core.TranscriptionFailure
import app.parley.core.TranscriptionState
import app.parley.fake.FakeAppGraph
import app.parley.navigation.LocalAppGraph
import app.parley.settings.SettingsRoute
import app.parley.settings.SettingsViewModel
import app.parley.ui.theme.ParleyTheme
import app.parley.updates.UpdateViewModel
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Audio from Drive goes to Gemini only after a dialog that says so. */
@RunWith(RobolectricTestRunner::class)
class GeminiConsentTest {
    @get:Rule val compose = createComposeRule()
    private val graph by lazy { FakeAppGraph(RuntimeEnvironment.getApplication(), MainScope()) }

    private fun text(id: Int) = RuntimeEnvironment.getApplication().getString(id)
    private fun shown(id: Int) = compose.onAllNodes(hasText(text(id), substring = true)).fetchSemanticsNodes().isNotEmpty()
    private fun tap(id: Int) { compose.onNodeWithText(text(id)).performClick(); compose.waitForIdle() }

    private fun improve(call: String, engine: Int = R.string.improve_with_gemini) {
        graph.transcription.geminiKeySet.value = true
        val viewModel = CallViewModel(graph, call, SavedStateHandle())
        compose.setContent { ParleyTheme { CompositionLocalProvider(LocalAppGraph provides graph) { CallRoute(viewModel) {} } } }
        compose.waitUntil(5_000) { viewModel.state.value.transcript != null }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(text(R.string.menu)).performClick()
        tap(engine)
    }

    private fun correct(call: String) = graph.transcripts.all.update { all ->
        val transcript = all.getValue(call)
        all + (call to transcript.copy(turns = transcript.turns.mapIndexed { i, turn -> if (i == 0) turn.copy(original = "x") else turn }))
    }

    @Test fun `a call that is only in Drive is sent after a yes, and the setting stays as it was`() {
        improve(IN_DRIVE)
        assertTrue(shown(R.string.gemini_drive_call_text))
        assertFalse(shown(R.string.replace_corrections_text))
        assertTrue(graph.transcription.asked.isEmpty())
        tap(R.string.gemini_drive_call_accept)
        assertEquals(listOf<Pair<String, Engine?>>(IN_DRIVE to Engine.GEMINI), graph.transcription.asked)
        assertFalse(graph.settings.settings.value.geminiFromDrive)
    }

    @Test fun `a no sends nothing`() {
        improve(IN_DRIVE)
        tap(R.string.cancel)
        assertTrue(graph.transcription.asked.isEmpty())
    }

    @Test fun `one dialog covers Drive and the corrections`() {
        correct(IN_DRIVE)
        improve(IN_DRIVE)
        assertTrue(shown(R.string.gemini_drive_call_text) && shown(R.string.replace_corrections_text))
        tap(R.string.gemini_drive_call_accept)
        assertEquals(1, graph.transcription.asked.size)
        assertFalse(shown(R.string.replace_corrections_text))
    }

    @Test fun `a call on the phone is not called a call from Drive`() {
        improve(ON_PHONE)
        assertFalse(shown(R.string.gemini_drive_call_text))
        assertEquals(listOf<Pair<String, Engine?>>(ON_PHONE to Engine.GEMINI), graph.transcription.asked)
    }

    @Test fun `asks after all when the file has left the phone since the last try`() {
        improve(ON_PHONE)
        assertEquals(1, graph.transcription.asked.size)
        val scans = graph.recordings.scans
        graph.transcription.state.value = TranscriptionState(failures = mapOf(ON_PHONE to TranscriptionFailure.GEMINI_OTHER))
        compose.waitForIdle()
        assertEquals("the library looks again at once", scans + 1, graph.recordings.scans)
        graph.recordings.change(ON_PHONE) { it.copy(localUri = null) }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(text(R.string.menu)).performClick()
        tap(R.string.improve_with_gemini)
        assertTrue(shown(R.string.gemini_drive_call_text))
        assertEquals("nothing more before the yes", 1, graph.transcription.asked.size)
    }

    @Test fun `transcribing again stays on the phone, so it asks nothing about Gemini`() {
        improve(IN_DRIVE, R.string.transcribe_again)
        assertFalse(shown(R.string.gemini_drive_call_text))
        assertEquals(listOf<Pair<String, Engine?>>(IN_DRIVE to Engine.ON_DEVICE), graph.transcription.asked)
    }

    @Test fun `the switch is there only with Gemini, asks before on, and is off at once`() {
        val viewModel = SettingsViewModel(graph)
        val updates = UpdateViewModel(graph)
        compose.setContent {
            ParleyTheme { CompositionLocalProvider(LocalAppGraph provides graph) { SettingsRoute(viewModel, updates, {}, {}, {}, {}) } }
        }
        compose.waitUntil(5_000) { shown(R.string.gemini) }
        assertFalse(shown(R.string.gemini_drive))
        graph.transcription.geminiKeySet.value = true
        graph.settings.settings.update { it.copy(geminiEnabled = true) }
        compose.waitUntil(5_000) { shown(R.string.gemini_drive) }
        val on = { graph.settings.settings.value.geminiFromDrive }
        compose.onNodeWithText(text(R.string.gemini_drive)).performScrollTo()
        tap(R.string.gemini_drive)
        assertTrue(shown(R.string.gemini_drive_text) && !on())
        tap(R.string.cancel)
        assertFalse(on())
        tap(R.string.gemini_drive)
        tap(R.string.gemini_accept)
        assertTrue(on())
        tap(R.string.gemini_drive)
        assertFalse(on())
        assertFalse(shown(R.string.gemini_drive_text))
    }

    private companion object { const val IN_DRIVE = "call-6.ogg"; const val ON_PHONE = "call-1.ogg" }
}
