package app.parley

import android.content.Intent
import app.parley.core.AppUpdate
import app.parley.core.InstallStep
import app.parley.core.UpdateProblem
import app.parley.core.UpdateStage
import app.parley.fake.FakeAppGraph
import app.parley.updates.UpdateUiState
import app.parley.updates.UpdateViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class UpdateViewModelTest {
    @get:Rule val main = MainDispatcherRule()
    private val graph by lazy { FakeAppGraph(RuntimeEnvironment.getApplication(), MainScope()) }
    private val updates get() = graph.updates
    private val viewModel by lazy { main.use(UpdateViewModel(graph)) }
    private val state: UpdateUiState get() = runBlocking { viewModel.state.first { it.supported == updates.state.value.supported } }

    private fun offer(version: String = "0.2.0", stage: UpdateStage = UpdateStage.READY) =
        updates.state.update { it.copy(update = AppUpdate(version, "", 1), stage = stage) }

    @Test fun `only an update that is ready gets a card`() {
        assertNull(state.forCard)
        UpdateStage.entries.forEach { stage ->
            offer(stage = stage)
            assertEquals(stage == UpdateStage.READY, state.forCard != null)
        }
        updates.state.update { it.copy(supported = false) }
        assertNull(runBlocking { viewModel.state.first { !it.supported } }.forCard)
    }

    @Test fun `a closed card stays closed for its version, also after a restart`() {
        offer()
        viewModel.dismiss()
        assertNull(state.forCard)
        val restarted = main.use(UpdateViewModel(graph))
        assertNull(runBlocking { restarted.state.first { it.supported } }.forCard)
        offer("0.3.0")
        assertEquals("0.3.0", state.forCard?.version)
    }

    @Test fun `nothing is installed without a tap, and two taps are one install`() {
        offer()
        state
        assertEquals(0, updates.installs)
        val confirm = InstallStep.Confirm(Intent("confirm"))
        updates.step = confirm
        updates.gate = CompletableDeferred()
        viewModel.install()
        assertTrue(state.installing)
        viewModel.install()
        updates.gate!!.complete(Unit)
        assertEquals(1, updates.installs)
        assertFalse(state.installing)
        assertEquals(confirm, state.step)
        viewModel.stepTaken()
        assertNull(state.step)
    }

    @Test fun `goes on after the permission was given, and stops when it was not`() {
        offer()
        updates.step = InstallStep.NeedsPermission(Intent("permission"))
        viewModel.install()
        viewModel.stepTaken()
        viewModel.permissionAnswered(false)
        assertEquals(1, updates.installs)
        viewModel.permissionAnswered(true)
        assertEquals(2, updates.installs)
    }

    @Test fun `a failure always has a reason to show`() {
        offer()
        viewModel.install()
        assertEquals("withdrawn meanwhile: the controller gives none", UpdateProblem.OTHER, state.failure)
        updates.state.update { it.copy(problem = UpdateProblem.INSTALL_FAILED) }
        viewModel.install()
        assertEquals(UpdateProblem.INSTALL_FAILED, state.failure)
        viewModel.failureSaid()
        assertNull(state.failure)
    }

    @Test fun `says that it downloads by itself only when it does`() {
        offer(stage = UpdateStage.AVAILABLE)
        assertTrue(state.downloadsByItself)
        updates.state.update { it.copy(problem = UpdateProblem.NOT_VERIFIED) }
        assertFalse(state.downloadsByItself)
        updates.state.update { it.copy(problem = null) }
        viewModel.setAutomatic(false)
        assertFalse(state.downloadsByItself)
        assertFalse(graph.settings.settings.value.checkForUpdates)
        assertEquals(1, updates.reschedules)
    }

    @Test fun `a download by hand may use mobile data, and is waiting until something happens`() {
        offer(stage = UpdateStage.AVAILABLE)
        viewModel.download()
        assertEquals(listOf(true), updates.downloads)
        assertTrue(state.downloadAsked)
        offer(stage = UpdateStage.DOWNLOADING)
        assertFalse(state.downloadAsked)
    }
}
