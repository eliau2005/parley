package app.parley

import android.Manifest.permission.READ_MEDIA_AUDIO
import android.os.LocaleList
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import app.parley.call.CallRoute
import app.parley.call.CallViewModel
import app.parley.core.CallLanguages
import app.parley.core.ModelState
import app.parley.core.Settings
import app.parley.fake.FakeAppGraph
import app.parley.languages.languageName
import app.parley.languages.languageNames
import app.parley.languages.suggestedLanguages
import app.parley.navigation.LocalAppGraph
import app.parley.navigation.ParleyNav
import app.parley.onboarding.OnboardingRoute
import app.parley.onboarding.OnboardingViewModel
import app.parley.settings.SettingsRoute
import app.parley.settings.SettingsViewModel
import app.parley.ui.theme.ParleyTheme
import app.parley.updates.UpdateViewModel
import java.util.Locale
import kotlinx.coroutines.MainScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** The languages of the calls, from the first question to changing one's mind. */
@RunWith(RobolectricTestRunner::class)
class CallLanguagesTest {
    @get:Rule val compose = createComposeRule()
    private val app = RuntimeEnvironment.getApplication()
    private fun graph(vararg languages: String, onboarded: Boolean = true) =
        FakeAppGraph(app, MainScope(), settings = Settings(onboardingDone = onboarded, callLanguages = languages.toSet()))

    private fun text(id: Int, vararg args: Any) = app.getString(id, *args)
    private fun shown(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    private fun tap(text: String) { compose.onNodeWithText(text).performClick(); compose.waitForIdle() }
    private fun show(graph: FakeAppGraph, content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent { ParleyTheme { CompositionLocalProvider(LocalAppGraph provides graph, content = content) } }
        compose.waitForIdle()
    }

    @Test fun `the phone's language is suggested, if Parley knows it`() {
        assertEquals(setOf("he"), suggestedLanguages(LocaleList.forLanguageTags("he-IL,en-US")))
        assertEquals("its old code", setOf("he"), suggestedLanguages(LocaleList(Locale("iw", "IL"))))
        assertEquals(setOf("en"), suggestedLanguages(LocaleList.forLanguageTags("en-GB")))
        assertEquals("no guess", emptySet<String>(), suggestedLanguages(LocaleList.forLanguageTags("fr-FR,en-US")))
        assertEquals(emptySet<String>(), suggestedLanguages(LocaleList.getEmptyLocaleList()))
    }

    @Test fun `names come from Android, in the language and order of the screen`() {
        assertEquals("English and Hebrew", languageNames(setOf("he", "en"), Locale.ENGLISH))
        assertEquals("אנגלית", languageName("en", Locale.forLanguageTag("he")))
        assertEquals("עברית", languageNames(setOf("he"), Locale.forLanguageTag("he")))
    }

    private fun setUp(vararg pick: String) {
        val graph = graph(onboarded = false).apply { transcription.models.value = ModelState.Missing; transcription.modelBytesOnPhone.value = 0 }
        val viewModel = OnboardingViewModel(graph, SavedStateHandle())
        show(graph) { OnboardingRoute(viewModel) }
        tap(text(R.string.get_started))
        compose.onNodeWithText(text(R.string.next)).assertIsNotEnabled()
        for (name in pick) { compose.onNodeWithText(name).performScrollTo(); tap(name) }
        tap(text(R.string.next))
        viewModel.next()
        compose.waitForIdle()
        val chosen = graph.settings.settings.value.callLanguages
        assertEquals(1, graph.transcription.languageChanges)
        assertTrue(graph.hints.languagesSeen)
        assertTrue(shown(text(R.string.model_text, languageNames(chosen, Locale.ENGLISH))))
        assertTrue("the size of just these", shown("${CallLanguages.bytes(chosen) / 1_000_000 + 1} MB") || shown("${CallLanguages.bytes(chosen) / 1_000_000} MB"))
        assertEquals(pick.toSet(), chosen.map { languageName(it, Locale.ENGLISH) }.toSet())
    }

    @Test fun `setting up for Hebrew`() = setUp("Hebrew")
    @Test fun `setting up for English`() = setUp("English")
    @Test fun `setting up for German`() = setUp("German")

    @Test fun `setting up for both`() = setUp("Hebrew", "English")

    @Test fun `a change says what it downloads and deletes, and does it only when saved`() {
        val graph = graph("he")
        val viewModel = SettingsViewModel(graph)
        val updates = UpdateViewModel(graph)
        show(graph) { SettingsRoute(viewModel, updates, {}, {}, {}, {}) }
        compose.onNodeWithText(text(R.string.call_languages)).performScrollTo()
        tap(text(R.string.call_languages))
        compose.onNodeWithText(text(R.string.save)).assertIsNotEnabled()
        tap("English")
        assertTrue(shown("136 MB"))
        assertTrue(shown(text(R.string.several_languages)))
        assertFalse(shown(text(R.string.languages_delete, "Hebrew")))
        compose.onNodeWithText("עברית", substring = true).performScrollTo().performClick()
        assertTrue(shown(text(R.string.languages_delete, "Hebrew")))
        assertFalse(shown(text(R.string.several_languages)))
        assertEquals(setOf("he"), graph.settings.settings.value.callLanguages)
        tap(text(R.string.save))
        assertEquals(setOf("en"), graph.settings.settings.value.callLanguages)
        assertEquals(1, graph.transcription.languageChanges)
    }

    @Test fun `German with English is one model, and English is not said to go`() {
        val graph = graph("en")
        val viewModel = SettingsViewModel(graph)
        val updates = UpdateViewModel(graph)
        show(graph) { SettingsRoute(viewModel, updates, {}, {}, {}, {}) }
        compose.onNodeWithText(text(R.string.call_languages)).performScrollTo()
        tap(text(R.string.call_languages))
        compose.onNodeWithText("German").performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue(shown("672 MB"))
        assertFalse(shown(text(R.string.languages_delete, "English")))
        assertFalse("nothing to choose between", shown(text(R.string.several_languages)))
    }

    @Test fun `a call can be transcribed in one language, where there are more`() {
        val graph = graph("he", "en")
        val viewModel = CallViewModel(graph, "call-1.ogg", SavedStateHandle())
        show(graph) { CallRoute(viewModel) {} }
        compose.waitUntil(5_000) { viewModel.state.value.transcript != null }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(text(R.string.menu)).performClick()
        tap(text(R.string.one_language))
        tap("English")
        assertEquals(listOf("call-1.ogg" to "en"), graph.transcription.askedIn)
    }

    @Test fun `with one language there is nothing to correct`() {
        val graph = graph("en")
        val viewModel = CallViewModel(graph, "call-1.ogg", SavedStateHandle())
        show(graph) { CallRoute(viewModel) {} }
        compose.waitUntil(5_000) { viewModel.state.value.transcript != null }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(text(R.string.menu)).performClick()
        assertTrue(shown(text(R.string.transcribe_again)))
        assertFalse(shown(text(R.string.one_language)))
    }

    @Test fun `whoever was never asked is told once`() {
        // The library has cards only when it can show calls.
        shadowOf(app).grantPermissions(READ_MEDIA_AUDIO)
        val graph = graph("he").apply { hints.languagesSeen = false }
        show(graph) { ParleyNav() }
        compose.waitUntil(5_000) { shown(text(R.string.languages_card_title)) }
        assertTrue(shown(text(R.string.languages_card_text, "Hebrew")))
        compose.onNodeWithContentDescription(text(R.string.close)).performClick()
        compose.waitForIdle()
        assertFalse(shown(text(R.string.languages_card_title)))
        assertTrue(graph.hints.languagesSeen)
        assertEquals(0, graph.transcription.languageChanges)
    }
}
