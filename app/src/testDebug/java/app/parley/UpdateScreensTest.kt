package app.parley

import android.Manifest.permission.READ_MEDIA_AUDIO
import android.app.Activity
import android.content.Intent
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.parley.core.AppUpdate
import app.parley.core.BackupProblem
import app.parley.core.InstallStep
import app.parley.core.UpdateProblem
import app.parley.core.UpdateStage
import app.parley.ui.common.ltr
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Updates in the real activity: what is offered where, and which of Android's screens a tap opens. */
@RunWith(RobolectricTestRunner::class)
class UpdateScreensTest {
    init { shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(READ_MEDIA_AUDIO) }

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val graph get() = (compose.activity.application as TestApp).graph
    private val started get() = shadowOf(compose.activity).nextStartedActivityForResult?.intent

    private fun text(id: Int, vararg arguments: Any) = compose.activity.getString(id, *arguments)
    private val ready get() = text(R.string.update_out, ltr("0.2.0"))
    private fun shown(text: String) =
        compose.onAllNodes(hasText(text) or hasContentDescription(text)).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(text: String) = compose.waitUntil(5_000) { shown(text) }
    private fun tap(id: Int) = compose.onNodeWithText(text(id)).performClick()

    /** Makes the update known while the list is already on the screen. */
    private fun offer(stage: UpdateStage = UpdateStage.READY) {
        waitFor(text(R.string.today))
        compose.waitForIdle()
        graph.updates.state.update { it.copy(update = AppUpdate("0.2.0", "### New\n- Dates", 1), stage = stage) }
        compose.waitForIdle()
    }

    private fun openSettings() {
        waitFor(text(R.string.menu))
        compose.onNodeWithContentDescription(text(R.string.menu)).performClick()
        tap(R.string.settings_title)
        waitFor(text(R.string.about_title))
        compose.onNodeWithText(text(R.string.about_title)).performScrollTo()
    }

    @Test fun `the banner asks Android's question only after a tap`() {
        graph.updates.step = InstallStep.Confirm(Intent("confirm"))
        offer()
        waitFor(ready)
        assertNull(started)
        assertEquals(0, graph.updates.installs)
        tap(R.string.update_install)
        compose.waitForIdle()
        assertEquals("confirm", started?.action)
        assertNull("asked once", started)
    }

    @Test fun `explains the missing permission before opening Android's screen, and goes on afterwards`() {
        val screen = Intent("permission")
        graph.updates.step = InstallStep.NeedsPermission(screen)
        offer()
        waitFor(ready)
        tap(R.string.update_install)
        waitFor(text(R.string.update_permission_title))
        assertNull(started)
        tap(R.string.update_permission_open)
        compose.waitForIdle()
        assertEquals("permission", started?.action)
        graph.updates.step = InstallStep.Confirm(Intent("confirm"))
        shadowOf(compose.activity.packageManager).setCanRequestPackageInstalls(true)
        compose.runOnUiThread { shadowOf(compose.activity).receiveResult(screen, Activity.RESULT_CANCELED, null) }
        compose.waitForIdle()
        assertEquals(2, graph.updates.installs)
        assertEquals("confirm", started?.action)
    }

    @Test fun `a problem that needs the user comes first, and a closed banner is gone`() {
        graph.backup.state.update { it.copy(problem = BackupProblem.NEEDS_SIGN_IN) }
        offer()
        waitFor(text(R.string.sign_in))
        assertEquals(false, shown(ready))
        graph.backup.state.update { it.copy(problem = null) }
        waitFor(ready)
        compose.onNodeWithContentDescription(text(R.string.update_dismiss)).performClick()
        compose.waitUntil(5_000) { !shown(ready) }
    }

    @Test fun `the banner leads to the channel and to GitHub, and its checkbox to no banner`() {
        offer(UpdateStage.AVAILABLE)
        waitFor(ready)
        fun opened() = shadowOf(compose.activity).nextStartedActivity?.dataString
        tap(R.string.update_channel)
        assertEquals("https://t.me/ParleyAndroid", opened())
        tap(R.string.update_star)
        assertEquals("https://github.com/eliau2005/parley", opened())
        tap(R.string.update_mute)
        compose.waitForIdle()
        assertEquals(false, graph.settings.settings.value.checkForUpdates)
        assertEquals("it can still be taken back", true, shown(ready))
        tap(R.string.update_install)
        waitFor(text(R.string.update_download_now))
        assertEquals("not without another tap", emptyList<Boolean>(), graph.updates.downloads)
    }

    @Test fun `settings check now and show what came of it`() {
        openSettings()
        compose.onNodeWithText(text(R.string.update_title)).performClick()
        waitFor(text(R.string.update_title))
        assertEquals(1, graph.updates.checks)
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(text(R.string.update_newest), substring = true)).fetchSemanticsNodes().isNotEmpty() }
        UpdateProblem.entries.forEach { problem ->
            graph.updates.state.update { it.copy(problem = problem) }
            compose.waitForIdle()
        }
        graph.updates.state.update { it.copy(problem = UpdateProblem.NO_NETWORK) }
        waitFor(text(R.string.update_problem_network))
        compose.onNodeWithText(text(R.string.update_title)).performClick()
        assertEquals(2, graph.updates.checks)
    }

    @Test fun `where updates are not Parley's business there is no sign of them`() {
        graph.updates.state.update { it.copy(supported = false) }
        offer()
        assertEquals(false, shown(ready))
        openSettings()
        listOf(R.string.update_title, R.string.update_auto).forEach { assertEquals(false, shown(text(it))) }
    }
}
