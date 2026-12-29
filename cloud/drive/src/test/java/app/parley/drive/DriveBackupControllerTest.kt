package app.parley.drive

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import app.parley.core.BackupContent
import app.parley.core.BackupProblem
import app.parley.core.ConnectStep
import app.parley.core.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DriveBackupControllerTest {
    @get:Rule val dir = TemporaryFolder()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(Dispatchers.Default)
    private lateinit var bench: Bench
    private lateinit var controller: DriveBackupController
    private val audio = ByteArray(1000) { it.toByte() }

    @Before fun setUp() {
        bench = Bench(dir.root)
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context, Configuration.Builder().setWorkerFactory(DriveWorkerFactory(bench.runner)).setExecutor(SynchronousExecutor()).build(),
        )
        controller = with(bench) {
            DriveBackupController(auth, tokens, client, store, status, recordings, transcripts, settings, runner, reconciler, BackupSchedule(context), scope)
        }
    }
    @After fun tearDown() { scope.cancel(); bench.drive.server.close() }

    private fun work(name: String): List<WorkInfo> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(name).get().filterNot { it.state.isFinished }

    private suspend fun waitFor(what: () -> Boolean) = withTimeout(10_000) { while (!what()) delay(20) }

    private fun networkArrives(work: WorkInfo) = WorkManagerTestInitHelper.getTestDriver(context)!!.setAllConstraintsMet(work.id)

    @Test fun `a changed transcript starts a run, only where transcripts are backed up`() = runBlocking {
        scope.launch { controller.watchTranscripts() }
        delay(200)
        bench.transcripts.say("a.ogg", "one")
        delay(200)
        assertTrue(work(BackupSchedule.NOW).isEmpty())

        bench.settings.update { it.copy(backupContent = BackupContent.TRANSCRIPTS) }
        delay(200)
        assertTrue("what was there before is not a change", work(BackupSchedule.NOW).isEmpty())
        bench.transcripts.say("a.ogg", "two")
        waitFor { work(BackupSchedule.NOW).size == 1 }
    }

    @Test fun `connecting remembers the account and schedules`() = runBlocking {
        bench.status.remember { DriveMemory() }
        assertSame(ConnectStep.Connected, controller.connect())
        val state = controller.state.value
        assertEquals(true to "me@example.com", state.connected to state.accountEmail)
        assertEquals(1, work(BackupSchedule.DAILY).size)
        assertTrue(DriveStore(bench.storeFile).memory.connected)
    }

    @Test fun `consent is handed over and its outcome taken back`() = runBlocking {
        bench.status.remember { DriveMemory() }
        val sender = PendingIntent.getActivity(context, 0, Intent(), PendingIntent.FLAG_IMMUTABLE).intentSender
        bench.auth.next = Grant.Consent(sender)
        assertEquals(ConnectStep.NeedsConsent(sender), controller.connect())
        assertFalse(controller.state.value.connected)
        assertSame(ConnectStep.Connected, controller.finishConnect(Intent()))
    }

    @Test fun `a missing OAuth client is reported as such`() = runBlocking {
        bench.auth.failure = DriveException(BackupProblem.NOT_CONFIGURED, "")
        assertEquals(BackupProblem.NOT_CONFIGURED, (controller.connect() as ConnectStep.Failed).problem)
        assertEquals(BackupProblem.NOT_CONFIGURED, controller.state.value.problem)
    }

    @Test fun `another account starts without the old one's folders`() = runBlocking {
        bench.store.update { it.copy(accountEmail = "old@example.com", copiesAccount = "old@example.com", folders = mapOf(DriveFolders.ROOT to "x")) }
        controller.connect()
        assertNull(controller.folderIntent())
    }

    @Test fun `another account does not cut off cloud-only calls, and the first one works again`() = runBlocking {
        val cloudOnly = bench.backedUp("cloud.ogg", audio, 1)
        bench.recordings.put(bench.recordings.row("cloud.ogg").copy(localUri = null))
        val here = bench.backedUp("here.ogg", audio, 2)
        val before = bench.recordings.row("cloud.ogg")

        controller.disconnect()
        bench.drive.files.clear()
        bench.drive.email = "other@example.com"
        controller.connect()
        // A copy made in the second account is, in turn, not for the first one to judge.
        val there = bench.drive.add("there", audio, RecordingFile.properties(recording("new.ogg")))
        assertTrue(controller.reconcile().isSuccess)
        assertEquals(before, bench.recordings.row("cloud.ogg"))
        assertNull("the phone still has the audio, for a copy in the new account", bench.recordings.row("here.ogg").remote)

        controller.disconnect()
        bench.drive.files.clear()
        bench.drive.files += listOf(cloudOnly, here)
        bench.drive.email = "me@example.com"
        controller.connect()
        assertTrue(controller.reconcile().isSuccess)
        assertEquals(cloudOnly.id, bench.recordings.row("cloud.ogg").remote?.fileId)
        assertEquals(there.id, bench.recordings.row("new.ogg").remote?.fileId)

        bench.drive.files -= cloudOnly
        controller.reconcile()
        assertNull("the first account can judge its own again", bench.recordings.row("cloud.ogg").remote)
    }

    @Test fun `connecting clears a kept problem, and a dismissed first sign-in keeps none`() = runBlocking {
        bench.status.report(BackupProblem.NEEDS_SIGN_IN)
        assertEquals(BackupProblem.NEEDS_SIGN_IN, DriveStore(bench.storeFile).memory.problem)
        controller.connect()
        assertNull(controller.state.value.problem)
        assertNull(DriveStore(bench.storeFile).memory.problem)

        controller.disconnect()
        bench.auth.failure = DriveException(BackupProblem.NEEDS_SIGN_IN, "")
        controller.finishConnect(null)
        assertEquals(BackupProblem.NEEDS_SIGN_IN, controller.state.value.problem)
        assertNull(DriveStore(bench.storeFile).memory.problem)
    }

    @Test fun `silent sign-in is for the connected account`() = runBlocking {
        bench.tokens.token()
        assertEquals("me@example.com", bench.auth.account)
    }

    @Test fun `a token of an unknown account is not kept`() = runBlocking {
        bench.drive.intercept = { FakeDrive.drop() }
        assertTrue(controller.connect() is ConnectStep.Failed)
        assertEquals(listOf("token-1"), bench.auth.cleared)
        assertEquals("me@example.com", controller.state.value.accountEmail)
    }

    @Test fun `reconcile waits for the upload at work`() = runBlocking {
        val free = CompletableDeferred<Unit>()
        val busy = launch { bench.runner.alone { free.await() } }
        yield()
        val reconcile = async { controller.reconcile() }
        delay(200)
        assertTrue(bench.drive.requests.isEmpty())
        free.complete(Unit)
        assertTrue(reconcile.await().isSuccess)
        busy.join()
    }

    @Test fun `disconnecting forgets the account, cancels the work and leaves Drive alone`() = runBlocking {
        controller.reschedule()
        bench.tokens.token()
        controller.disconnect()
        assertFalse(controller.state.value.connected)
        assertTrue(work(BackupSchedule.DAILY).isEmpty() && work(BackupSchedule.NOW).isEmpty())
        assertEquals(DriveMemory(copiesAccount = "me@example.com"), DriveStore(bench.storeFile).memory)
        assertTrue(bench.drive.requests.isEmpty())
    }

    @Test fun `with backup off nothing is scheduled`() = runBlocking {
        controller.reschedule()
        assertEquals(1, work(BackupSchedule.DAILY).size)
        bench.settings.update { Settings(backupEnabled = false) }
        controller.reschedule()
        controller.backUpNow()
        delay(300)
        assertTrue(work(BackupSchedule.DAILY).isEmpty() && work(BackupSchedule.NOW).isEmpty())
    }

    @Test fun `the network rule follows the settings`() = runBlocking {
        controller.reschedule()
        assertEquals(NetworkType.UNMETERED, work(BackupSchedule.NOW).single().constraints.requiredNetworkType)
        bench.settings.update { it.copy(backupOnMeteredNetwork = true) }
        controller.reschedule()
        assertEquals(NetworkType.CONNECTED, work(BackupSchedule.NOW).single().constraints.requiredNetworkType)
        assertEquals(NetworkType.CONNECTED, work(BackupSchedule.DAILY).single().constraints.requiredNetworkType)
    }

    @Test fun `the worker backs up`() = runBlocking {
        bench.onPhone("a.ogg", audio, 1)
        controller.backUpNow()
        waitFor { work(BackupSchedule.NOW).isNotEmpty() }
        networkArrives(work(BackupSchedule.NOW).single())
        waitFor { work(BackupSchedule.NOW).isEmpty() }
        assertNotNull(bench.recordings.row("a.ogg").remote)
        assertNotNull(controller.folderIntent())
    }

    @Test fun `back up now does not wait for the pause between retries`() = runBlocking {
        bench.onPhone("a.ogg", audio, 1)
        bench.drive.intercept = { FakeDrive.drop() }
        controller.backUpNow()
        waitFor { work(BackupSchedule.NOW).isNotEmpty() }
        val first = work(BackupSchedule.NOW).single()
        networkArrives(first)
        waitFor { work(BackupSchedule.NOW).single().let { it.runAttemptCount == 1 && it.state == WorkInfo.State.ENQUEUED } }

        controller.backUpNow()
        waitFor { work(BackupSchedule.NOW).singleOrNull()?.let { it.id != first.id } == true }
        assertEquals(0, work(BackupSchedule.NOW).single().runAttemptCount)
    }

    @Test fun `a restore that fails after connecting is finished by the next run`() = runBlocking {
        val old = transcript("b.ogg", "corrected", original = "heard")
        bench.drive.add("t", FakeFormat.write(recording("b.ogg"), old), RecordingFile.ofTranscript(recording("b.ogg"), "").appProperties)
        controller.connect()
        bench.drive.intercept = { r -> FakeDrive.drop().takeIf { r.url.queryParameter("alt") == "media" } }
        assertTrue(controller.reconcile().isFailure)
        assertTrue(DriveStore(bench.storeFile).memory.restorePending)
        waitFor { work(BackupSchedule.NOW).isNotEmpty() }

        bench.drive.intercept = { null }
        bench.run()
        assertEquals(old, bench.transcripts.all.value["b.ogg"])
    }

    @Test fun `what was seen in Drive is remembered for its account only`() {
        val known = mapOf("a.ogg" to KnownTranscript("f", "1", "2"))
        val memory = DriveMemory(copiesAccount = "me@example.com", transcripts = known).disconnected()
        assertEquals(known, memory.connectedTo("me@example.com", emptySet()).transcripts)
        assertTrue(memory.connectedTo("other@example.com", emptySet()).transcripts.isEmpty())
    }

    @Test fun `a failed reconcile is a failure and not an exception`() = runBlocking {
        bench.drive.intercept = { FakeDrive.drop() }
        assertTrue(controller.reconcile().isFailure)
        assertEquals(BackupProblem.NO_NETWORK, controller.state.value.problem)
    }
}
