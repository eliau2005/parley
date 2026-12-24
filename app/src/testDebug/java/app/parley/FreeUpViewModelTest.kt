package app.parley

import androidx.lifecycle.SavedStateHandle
import app.parley.background.NetworkStatus
import app.parley.core.BackupProblem
import app.parley.core.FreeUpPlan
import app.parley.core.KeepReason
import app.parley.fake.FakeAppGraph
import app.parley.fake.SampleData
import app.parley.freeup.FileAge
import app.parley.freeup.FreeUpStep
import app.parley.freeup.FreeUpViewModel
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.IOException
import java.time.Duration
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
class FreeUpViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private var now = 0L
    private val graph by lazy { FakeAppGraph(RuntimeEnvironment.getApplication(), MainScope()) }
    private fun viewModel() = FreeUpViewModel(graph, SavedStateHandle(), { now }, main.dispatcher).apply { choose(FileAge.ANY) }
    private val FreeUpViewModel.step get() = state.value.step
    private val asked get() = graph.space.requested.size

    @Test fun `opening the screen checks, and asks Android for nothing`() {
        val viewModel = viewModel()
        assertTrue(viewModel.step is FreeUpStep.Verified)
        assertEquals(listOf(0), graph.space.verified)
        assertEquals(0, asked)
    }

    @Test fun `ages are chosen from one check, and only what is shown is removed`() {
        val old = SampleData.calls.first().copy(id = "old", localUri = "content://old", startedAt = Instant.now().minus(Duration.ofDays(40)))
        graph.recordings.all.update { it + old }
        val viewModel = FreeUpViewModel(graph, SavedStateHandle(), { now }, main.dispatcher)
        fun ids() = (viewModel.step as FreeUpStep.Verified).plan.removable.map { it.id }
        assertEquals("a month is where it starts", listOf("old"), ids())
        val recent = (viewModel.step as FreeUpStep.Verified).plan.kept[KeepReason.TOO_RECENT]
        assertTrue(recent!! > 0)
        viewModel.choose(FileAge.THREE_MONTHS)
        assertEquals(emptyList<String>(), ids())
        viewModel.remove()
        assertEquals(0, asked)
        viewModel.choose(FileAge.MONTH)
        viewModel.remove()
        assertEquals(listOf("old"), graph.space.requested.single().removable.map { it.id })
        assertEquals(1, graph.space.verified.size)
    }

    @Test fun `the check starts again by itself when the internet returns`() {
        graph.network.status.value = NetworkStatus(online = false, metered = true)
        val viewModel = viewModel()
        assertEquals(FreeUpStep.CannotCheck(BackupProblem.NO_NETWORK), viewModel.step)
        graph.network.status.value = NetworkStatus(online = true, metered = true)
        assertTrue(viewModel.step is FreeUpStep.Verified)
    }

    @Test fun `the delete dialog follows only the button, once, with the verified plan`() = runTest {
        val viewModel = viewModel()
        var dialogs = 0
        backgroundScope.launch(main.dispatcher) { viewModel.deleteRequests.collect { dialogs++ } }
        val plan = (viewModel.step as FreeUpStep.Verified).plan
        assertEquals(0, dialogs)
        viewModel.remove()
        viewModel.remove()
        assertEquals(1 to listOf(plan), dialogs to graph.space.requested)
        assertEquals(FreeUpStep.Removing, viewModel.step)

        viewModel.onDeleteDialogClosed(confirmed = true)
        assertEquals(FreeUpStep.Done(plan.bytes), viewModel.step)
        assertTrue(plan.removable.all { graph.recordings.get(it.id)!!.localUri == null })
    }

    @Test fun `without a verified plan the button does nothing`() {
        graph.space.failure = IOException()
        val viewModel = viewModel()
        assertEquals(FreeUpStep.CannotCheck(BackupProblem.OTHER), viewModel.step)
        viewModel.remove()
        assertEquals(0, asked)
    }

    @Test fun `an empty plan cannot be removed`() {
        graph.space.plan = FreeUpPlan(emptyList(), mapOf(KeepReason.TOO_RECENT to 3))
        viewModel().remove()
        assertEquals(0, asked)
    }

    @Test fun `a plan is good for eight minutes from the start of its check, then it is checked again instead of used`() {
        val viewModel = viewModel()
        now += 8 * 60_000
        viewModel.remove()
        assertEquals(0 to 2, asked to graph.space.verified.size)
        now += 8 * 60_000 - 1
        viewModel.remove()
        assertEquals(1, asked)
    }

    @Test fun `a plan the space manager refuses is checked again, without a crash`() = runTest {
        val viewModel = viewModel()
        graph.space.verify(0).first { it.plan == null }
        viewModel.remove()
        assertEquals(0, asked)
        assertTrue(viewModel.step is FreeUpStep.Verified)
        viewModel.remove()
        assertEquals(1, asked)
    }

    @Test fun `denying Android's dialog leads back to the plan, after looking at what is really gone`() {
        val viewModel = viewModel()
        graph.space.removes = false
        viewModel.remove()
        viewModel.onDeleteDialogClosed(confirmed = false)
        assertTrue(viewModel.step is FreeUpStep.Verified)
        assertEquals(1, graph.space.confirmed.size)
    }

    @Test fun `an answer that arrives after process death removes nothing by itself`() {
        val viewModel = viewModel()
        viewModel.onDeleteDialogClosed(confirmed = true)
        assertEquals(0, graph.space.confirmed.size)
        assertTrue(viewModel.step is FreeUpStep.Verified)
    }

    @Test fun `backup off, signed out and offline are three different messages`() = runTest {
        graph.settings.update { it.copy(backupEnabled = false) }
        val viewModel = viewModel()
        assertEquals(FreeUpStep.BackupOff, viewModel.step)

        graph.backup.state.update { it.copy(problem = BackupProblem.NEEDS_SIGN_IN) }
        graph.settings.update { it.copy(backupEnabled = true) }
        assertEquals(FreeUpStep.CannotCheck(BackupProblem.NEEDS_SIGN_IN), viewModel.step)

        graph.network.status.value = NetworkStatus(online = false, metered = true)
        graph.backup.state.update { it.copy(problem = null) }
        assertEquals(FreeUpStep.CannotCheck(BackupProblem.NO_NETWORK), viewModel.step)
        assertEquals(emptyList<Int>(), graph.space.verified)
    }
}
