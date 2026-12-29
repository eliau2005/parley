package app.parley

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import app.parley.core.CallLength
import app.parley.core.GeminiRule
import app.parley.fake.FakeAppGraph
import app.parley.navigation.LocalAppGraph
import app.parley.settings.GeminiCallsRoute
import app.parley.settings.GeminiCallsViewModel
import app.parley.settings.GeminiShare
import app.parley.settings.geminiShare
import app.parley.ui.common.isolate
import app.parley.ui.common.ltr
import app.parley.ui.theme.ParleyTheme
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Nothing goes to Google by itself before a complete choice, its Save and a yes. */
@RunWith(RobolectricTestRunner::class)
class GeminiCallsTest {
    @get:Rule val compose = createComposeRule()
    private val graph by lazy { FakeAppGraph(RuntimeEnvironment.getApplication(), MainScope()) }
    private val settings get() = graph.settings.settings.value
    private var closed = 0

    private fun text(id: Int) = RuntimeEnvironment.getApplication().getString(id)
    private fun shown(id: Int) = compose.onAllNodes(hasText(text(id))).fetchSemanticsNodes().isNotEmpty()
    private fun pick(text: String) {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(text))
        compose.onNode(hasText(text) and !hasSetTextAction()).performClick()
        compose.waitForIdle()
    }
    private fun pick(id: Int) = pick(text(id))
    private val save get() = compose.onNodeWithText(text(R.string.save))

    private fun open() {
        graph.transcription.geminiKeySet.value = true
        val viewModel = GeminiCallsViewModel(graph)
        compose.setContent { ParleyTheme { CompositionLocalProvider(LocalAppGraph provides graph) { GeminiCallsRoute(viewModel) { closed++ } } } }
        compose.waitUntil(5_000) { shown(R.string.gemini_share_all) }
    }

    @Test fun `all calls go only after a yes`() {
        open()
        pick(R.string.gemini_share_all)
        save.performClick()
        assertTrue(shown(R.string.gemini_auto_text) && !settings.geminiEnabled)
        compose.onNodeWithText(text(R.string.cancel)).performClick()
        assertFalse(settings.geminiEnabled)
        save.performClick()
        compose.onNodeWithText(text(R.string.gemini_accept)).performClick()
        compose.waitForIdle()
        assertEquals(GeminiShare.ALL to 1, settings.geminiShare to closed)
    }

    @Test fun `with nothing changed the button only closes`() {
        open()
        assertFalse(shown(R.string.save))
        compose.onNodeWithText(text(R.string.done)).assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(GeminiShare.NONE to 1, settings.geminiShare to closed)
        assertEquals("nothing was saved", 0, graph.transcription.rescheduled)
    }

    @Test fun `long calls of one person, once both are said`() {
        val person = runBlocking { graph.recordings.parties().first() }.first { it.name != null }
        open()
        pick(R.string.gemini_share_some)
        save.assertIsNotEnabled()
        assertTrue(shown(R.string.gemini_calls_no_condition))
        pick(R.string.gemini_length_at_least)
        save.assertIsEnabled()
        val field = compose.onNode(hasSetTextAction())
        field.performTextReplacement("")
        assertTrue(shown(R.string.gemini_calls_no_minutes))
        field.performTextReplacement("12")
        pick(R.string.gemini_only_people)
        save.assertIsNotEnabled()
        assertTrue(shown(R.string.gemini_calls_no_people))
        pick(isolate(person.name!!))
        save.performClick()
        compose.onNodeWithText(text(R.string.gemini_accept)).performClick()
        compose.waitForIdle()
        assertEquals(GeminiShare.SOME to GeminiRule(setOf(person.key), CallLength.AT_LEAST, 12), settings.geminiShare to settings.geminiRule)
    }

    @Test fun `someone who is not in the library any more can be taken out, and going back to by hand asks nothing`() {
        graph.settings.settings.update { it.copy(geminiEnabled = true, geminiFromDrive = true, geminiRule = GeminiRule(setOf("0599999999"))) }
        open()
        pick(ltr("0599999999").let { gone -> if (compose.onAllNodes(hasText(gone)).fetchSemanticsNodes().isEmpty()) isolate("0599999999") else gone })
        save.assertIsNotEnabled()
        pick(R.string.gemini_share_none)
        save.performClick()
        compose.waitForIdle()
        assertFalse(settings.geminiEnabled || settings.geminiFromDrive)
        assertEquals(1, closed)
    }
}
