package app.parley

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.parley.fake.FakeAppGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/** Stands in for ParleyApp: the same screens over the in-memory graph. */
class TestApp : Application(), HasAppGraph {
    override val graph: FakeAppGraph by lazy { FakeAppGraph(this, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)) }
}

/**
 * Replaces the main dispatcher for one test. View models that also work on background threads go through [use], so that
 * nothing of theirs is still running when the dispatcher is taken away again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(val dispatcher: TestDispatcher = UnconfinedTestDispatcher()) : TestWatcher() {
    private val used = mutableListOf<ViewModel>()

    fun <T : ViewModel> use(viewModel: T): T = viewModel.also(used::add)

    override fun starting(description: Description) = Dispatchers.setMain(dispatcher)

    override fun finished(description: Description) {
        runBlocking { used.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() } }
        Dispatchers.resetMain()
    }
}
