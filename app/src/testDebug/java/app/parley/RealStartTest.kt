package app.parley

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The real application over the real modules: a first start opens onboarding, and declining everything opens the library. */
@RunWith(RobolectricTestRunner::class)
@Config(application = ParleyApp::class)
class RealStartTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun waitFor(id: Int) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasText(compose.activity.getString(id))).fetchSemanticsNodes().isNotEmpty()
    }
    private fun tap(id: Int) { waitFor(id); compose.onNodeWithText(compose.activity.getString(id)).performClick() }

    @Test fun `first start, everything declined`() {
        tap(R.string.get_started)
        waitFor(R.string.call_languages)
        // Robolectric's phone is in English.
        tap(R.string.next)
        waitFor(R.string.permissions_title)
        tap(R.string.not_now)
        waitFor(R.string.model_title)
        tap(R.string.not_now)
        waitFor(R.string.connect_drive)
        tap(R.string.not_now)
        waitFor(R.string.no_access_title)
        compose.onNodeWithText(compose.activity.getString(R.string.allow_access)).assertIsDisplayed()
        val graph = (compose.activity.application as ParleyApp).graph
        assertFalse(graph.backup.state.value.connected)
        assertTrue(graph.workerFactories.size == 3)
    }
}
