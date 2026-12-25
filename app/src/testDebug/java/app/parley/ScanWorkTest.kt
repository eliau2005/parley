package app.parley

import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import app.parley.background.AppWorkerFactory
import app.parley.background.ScanWorker
import app.parley.fake.FakeAppGraph
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class ScanWorkTest {
    private val app = RuntimeEnvironment.getApplication()

    @Before fun workManager() = WorkManagerTestInitHelper.initializeTestWorkManager(app)

    private fun waiting() = WorkManager.getInstance(app).getWorkInfosForUniqueWork("scan-again").get().filter { !it.state.isFinished }

    /** Its last change may come while nobody is listening for one, and the regular look can be hours away. */
    @Test fun `a call that is still being written is looked at again soon`() = runTest {
        val graph = FakeAppGraph(app, backgroundScope)
        suspend fun scan() = TestListenableWorkerBuilder<ScanWorker>(app).setWorkerFactory(AppWorkerFactory(graph.newCalls, graph.export)).build().doWork()

        assertEquals(ListenableWorker.Result.success(), scan())
        assertTrue(waiting().isEmpty())

        graph.recordings.unfinished = true
        scan()
        val again = waiting().single()
        assertEquals(WorkInfo.State.ENQUEUED, again.state)
        assertTrue(again.initialDelayMillis in 1..120_000)
    }
}
