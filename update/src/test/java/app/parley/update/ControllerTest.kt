package app.parley.update

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import app.parley.core.InstallStep
import app.parley.core.Settings
import app.parley.core.SettingsRepository
import app.parley.core.UpdateProblem
import app.parley.core.UpdateStage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.time.Clock

@RunWith(RobolectricTestRunner::class)
class ControllerTest {
    @get:Rule val folder = TemporaryFolder()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val server = MockWebServer()
    private val settings = object : SettingsRepository {
        override val settings = MutableStateFlow(Settings())
        override suspend fun current() = settings.value
        override suspend fun update(change: (Settings) -> Settings) = settings.update(change)
    }
    private val installer = object : ApkInstaller {
        var permission: Intent? = null
        var question: Intent? = Intent("confirm")
        var begun = 0
        var fail: () -> Unit = {}
        override fun permissionScreen() = permission
        override suspend fun begin(apk: File, onFailure: () -> Unit) = question.also { begun++; fail = onFailure }
    }
    private val schedule = UpdateSchedule(context)
    private lateinit var updater: Updater
    private lateinit var controller: GitHubUpdateController

    @Before fun setUp() {
        server.start()
        make(supported = true)
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context, Configuration.Builder().setExecutor(SynchronousExecutor())
                .setWorkerFactory(UpdateWorkerFactory(updater, settings, schedule)).build(),
        )
    }

    @After fun tearDown() = server.close()

    private fun make(supported: Boolean) {
        val http = OkHttpClient()
        val releases = GitHubReleases(http, server.url("/latest").toString(), Clock.systemUTC(), server.url("/").toString())
        updater = Updater(releases, http, UpdateStore(folder.root), { null }, 1_000, supported, Clock.systemUTC()) { Long.MAX_VALUE }
        controller = GitHubUpdateController(updater, installer, schedule, settings)
    }

    private fun work(name: String) =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(name).get().lastOrNull { !it.state.isFinished }

    private fun release() = server.enqueue(MockResponse.Builder().body(
        """{"tag_name":"v0.2.0","assets":[{"name":"parley-0.2.0.apk","size":3,
           "digest":"sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad","browser_download_url":"${server.url("/a.apk")}"}]}""",
    ).build())

    private fun makeReady() = runBlocking {
        release()
        controller.checkNow()
        server.enqueue(MockResponse.Builder().body("abc").build())
        updater.download()
        assertEquals(UpdateStage.READY, controller.state.value.stage)
    }

    @Test fun `the daily check follows the setting`() = runBlocking {
        controller.reschedule()
        assertEquals(NetworkType.CONNECTED, work(UpdateSchedule.CHECK)?.constraints?.requiredNetworkType)
        settings.update { it.copy(checkForUpdates = false) }
        controller.reschedule()
        assertNull(work(UpdateSchedule.CHECK))
    }

    @Test fun `the daily check asks at most once a day, and downloads only on an unmetered network`() {
        runBlocking { controller.reschedule() }
        val driver = WorkManagerTestInitHelper.getTestDriver(context)!!
        val id = work(UpdateSchedule.CHECK)!!.id
        release()
        driver.setAllConstraintsMet(id)
        val deadline = System.currentTimeMillis() + 10_000
        while (work(UpdateSchedule.DOWNLOAD) == null && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals(NetworkType.UNMETERED, work(UpdateSchedule.DOWNLOAD)?.constraints?.requiredNetworkType)
        assertEquals(WorkInfo.State.ENQUEUED, work(UpdateSchedule.DOWNLOAD)?.state)
        driver.setPeriodDelayMet(id)
        driver.setAllConstraintsMet(id)
        Thread.sleep(200)
        assertEquals(1, server.requestCount)
    }

    @Test fun `opening Parley asks at most once an hour, and not when that is turned off`() = runBlocking {
        settings.update { it.copy(checkForUpdates = false) }
        controller.opened()
        assertEquals(0, server.requestCount)
        settings.update { it.copy(checkForUpdates = true) }
        release()
        controller.opened()
        controller.opened()
        assertEquals(1, server.requestCount)
        assertEquals("0.2.0", controller.state.value.update?.version)
        assertEquals(NetworkType.UNMETERED, work(UpdateSchedule.DOWNLOAD)?.constraints?.requiredNetworkType)
    }

    @Test fun `mobile data only when asked for`() = runBlocking {
        release()
        controller.checkNow()
        assertEquals(NetworkType.UNMETERED, work(UpdateSchedule.DOWNLOAD)?.constraints?.requiredNetworkType)
        controller.download(allowMetered = true)
        assertEquals(NetworkType.CONNECTED, work(UpdateSchedule.DOWNLOAD)?.constraints?.requiredNetworkType)
    }

    @Test fun `with the daily check off, an app start stops only a download nobody asked for`() = runBlocking {
        settings.update { it.copy(checkForUpdates = false) }
        release()
        controller.checkNow()
        controller.reschedule()
        assertNull(work(UpdateSchedule.DOWNLOAD))
        controller.download(allowMetered = true)
        controller.reschedule()
        assertEquals(NetworkType.CONNECTED, work(UpdateSchedule.DOWNLOAD)?.constraints?.requiredNetworkType)
    }

    @Test fun `asks for the permission first, then returns Android's question`() = runBlocking {
        makeReady()
        installer.permission = Intent("permission")
        assertEquals("permission", (controller.install() as InstallStep.NeedsPermission).intent.action)
        assertEquals(0, installer.begun)
        installer.permission = null
        assertEquals("confirm", (controller.install() as InstallStep.Confirm).intent.action)
        assertNull("saying no is not a problem", controller.state.value.problem)
        assertEquals(UpdateStage.READY, controller.state.value.stage)
        installer.fail()
        assertEquals(UpdateProblem.INSTALL_FAILED, controller.state.value.problem)
    }

    @Test fun `a file Android refuses is a problem, and it may be tried again`() = runBlocking {
        makeReady()
        installer.question = null
        assertEquals(InstallStep.Failed, controller.install())
        assertEquals(UpdateProblem.INSTALL_FAILED, controller.state.value.problem)
        assertEquals(UpdateStage.READY, controller.state.value.stage)
    }

    @Test fun `does nothing when a store updates Parley`() = runBlocking {
        make(supported = false)
        controller.checkNow()
        controller.opened()
        controller.reschedule()
        controller.download(true)
        assertEquals(InstallStep.Failed, controller.install())
        assertEquals(0, server.requestCount)
        assertNull(work(UpdateSchedule.CHECK))
        assertTrue(!controller.state.value.supported)
    }
}
