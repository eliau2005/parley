package app.parley

import android.content.Context
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.parley.ui.common.isolate
import app.parley.ui.common.ltr
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Walks through the real activity in both languages: a missing or malformed string on any screen fails here. */
@RunWith(ParameterizedRobolectricTestRunner::class)
class NavigationTest(language: String) {
    init { RuntimeEnvironment.setQualifiers("+$language") }

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val context: Context get() = compose.activity
    private fun text(id: Int) = context.getString(id)
    private fun waitFor(text: String) = compose.waitUntil(5_000) {
        compose.onAllNodes(hasText(text) or hasContentDescription(text)).fetchSemanticsNodes().isNotEmpty()
    }
    private fun tap(id: Int) { compose.onNodeWithText(text(id)).performClick() }
    private fun tapIcon(id: Int) { compose.onNodeWithContentDescription(text(id)).performClick() }

    @Test fun `every screen opens and leads back to the library`() {
        waitFor(text(R.string.today))
        compose.onNode(hasContentDescription("דניאל הרט", substring = true) and hasContentDescription("9:18", substring = true))
            .performClick()
        waitFor(text(R.string.waiting_to_transcribe))
        tapIcon(R.string.back)

        waitFor(text(R.string.tab_people))
        tap(R.string.tab_people)
        waitFor(isolate("דניאל הרט"))
        compose.onNodeWithText(isolate("דניאל הרט")).performClick()
        val calls = context.resources.getQuantityString(R.plurals.calls, 2, 2)
        waitFor(context.getString(R.string.number_and_calls, ltr("0730000003"), calls))
        tapIcon(R.string.back)

        waitFor(text(R.string.menu))
        tapIcon(R.string.menu)
        tap(R.string.activity_title)
        waitFor(context.getString(R.string.backed_up_of, 6, 8))
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }

        waitFor(text(R.string.menu))
        tapIcon(R.string.menu)
        tap(R.string.free_up_title)
        waitFor(text(R.string.staying_on_phone))
        assertEquals(0, (context.applicationContext as TestApp).graph.space.requested.size)
        tapIcon(R.string.back)

        waitFor(text(R.string.menu))
        tapIcon(R.string.menu)
        tap(R.string.settings_title)
        waitFor(text(R.string.backup_switch))
        compose.onNodeWithText(text(R.string.about_title)).performScrollTo().performClick()
        waitFor(text(R.string.credits))
        compose.onNodeWithText(ltr("sherpa-onnx")).assertIsDisplayed()
        tapIcon(R.string.back)
        waitFor(text(R.string.backup_switch))
        compose.onNodeWithText(text(R.string.words_title)).performScrollTo().performClick()
        waitFor(text(R.string.words_empty_title))
        tapIcon(R.string.back)
        waitFor(text(R.string.backup_switch))
        (context.applicationContext as TestApp).graph.transcription.geminiKeySet.value = true
        waitFor(text(R.string.gemini_calls))
        compose.onNodeWithText(text(R.string.gemini_calls)).performScrollTo().performClick()
        waitFor(text(R.string.gemini_share_none_detail))
        tapIcon(R.string.back)
        waitFor(text(R.string.backup_switch))
    }

    @Test fun `screen readers hear a choice as chosen and a switch as a switch`() {
        waitFor(text(R.string.today))
        fun chosen(id: Int) = compose.onNodeWithText(text(id)).fetchSemanticsNode().config
        assertEquals(Role.RadioButton, chosen(R.string.tab_calls)[SemanticsProperties.Role])
        assertEquals(true, chosen(R.string.tab_calls)[SemanticsProperties.Selected])
        assertEquals(false, chosen(R.string.tab_people)[SemanticsProperties.Selected])
        tapIcon(R.string.menu)
        tap(R.string.settings_title)
        waitFor(text(R.string.metered))
        listOf(R.string.backup_switch, R.string.metered).forEach {
            assertEquals(text(it), Role.Switch, chosen(it)[SemanticsProperties.Role])
        }
    }

    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun languages() = listOf("en", "iw")
    }
}
