package app.parley.drive

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import app.parley.core.BackupProblem
import app.parley.core.FreeUpPlan
import app.parley.core.KeepReason
import app.parley.core.RemoteCopy
import app.parley.core.VerifyProgress
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class DriveSpaceManagerTest {
    @get:Rule val dir = TemporaryFolder()
    private lateinit var bench: Bench
    private val audio = ByteArray(1000) { it.toByte() }

    @Before fun setUp() { bench = Bench(dir.root) }
    @After fun tearDown() = bench.drive.server.close()

    @Volatile private var clock = 1_000L

    private fun manager(batch: Int = 1000) = DriveSpaceManager(
        bench.recordings, bench.client, bench.phone, bench.phone, batch,
        now = { START + Duration.ofDays(100) }, elapsedMs = { clock },
    )
    private suspend fun plan(days: Int = 30, manager: DriveSpaceManager = manager()) = manager.verify(days).toList().last().plan!!
    private fun FreeUpPlan.ids() = removable.map { it.id }

    private fun assertKept(why: KeepReason, count: Int = 1) = runBlocking {
        val plan = plan()
        assertEquals(emptyList<String>(), plan.ids())
        assertEquals(mapOf(why to count), plan.kept)
    }

    @Test fun `a file that Drive holds may go`() = runBlocking {
        bench.backedUp("a.ogg", audio, 1)
        manager().verify(30).test {
            assertEquals(VerifyProgress(0, 1, null), awaitItem())
            assertEquals(VerifyProgress(1, 1, null), awaitItem())
            val last = awaitItem()
            assertEquals(listOf("a.ogg"), last.plan!!.ids())
            assertEquals(1000L, last.plan!!.bytes)
            assertTrue(last.plan!!.kept.isEmpty())
            awaitComplete()
        }
    }

    @Test fun `trashed in Drive is kept`() { bench.backedUp("a.ogg", audio, 1).trashed = true; assertKept(KeepReason.MISSING_IN_DRIVE) }

    @Test fun `gone from Drive is kept`() { bench.drive.files -= bench.backedUp("a.ogg", audio, 1); assertKept(KeepReason.MISSING_IN_DRIVE) }

    @Test fun `another size is kept`() { bench.backedUp("a.ogg", audio, 1).size = 999; assertKept(KeepReason.CONTENT_DIFFERS) }

    @Test fun `no size is kept`() { bench.backedUp("a.ogg", audio, 1).size = null; assertKept(KeepReason.CONTENT_DIFFERS) }

    @Test fun `another checksum is kept`() { bench.backedUp("a.ogg", audio, 1).md5 = "0".repeat(32); assertKept(KeepReason.CONTENT_DIFFERS) }

    @Test fun `no checksum is kept`() { bench.backedUp("a.ogg", audio, 1).md5 = null; assertKept(KeepReason.CONTENT_DIFFERS) }

    @Test fun `the phone's bytes are read now and not taken from the catalogue`() {
        bench.backedUp("a.ogg", audio, 1)
        bench.phone.files.replaceAll { _, bytes -> bytes.copyOf().also { it[500] = 1 } }
        assertKept(KeepReason.CONTENT_DIFFERS)
    }

    @Test fun `an empty file is kept`() { bench.backedUp("a.ogg", ByteArray(0), 1); assertKept(KeepReason.CONTENT_DIFFERS) }

    @Test fun `no word on the trash is kept`() {
        bench.backedUp("a.ogg", audio, 1)
        bench.drive.intercept = {
            FakeDrive.ok("""{"id":"drive-1","size":"1000","md5Checksum":"${md5(audio)}","appProperties":{"parley_id":"a.ogg"}}""")
        }
        assertKept(KeepReason.MISSING_IN_DRIVE)
    }

    @Test fun `a file of another recording is kept`() {
        val other = bench.drive.add("x", audio, RecordingFile.properties(recording("other.ogg")))
        bench.onPhone("a.ogg", audio, 1, remote = RemoteCopy(other.id, other.md5, 1000, START))
        assertKept(KeepReason.MISSING_IN_DRIVE)
    }

    @Test fun `an unreadable local file is kept`() { bench.backedUp("a.ogg", audio, 1); bench.phone.files.clear(); assertKept(KeepReason.UNREADABLE) }

    @Test fun `a file Android could not ask about is kept`() {
        bench.backedUp("a.ogg", audio, 1)
        val row = bench.recordings.row("a.ogg")
        bench.phone.files["file:///sdcard/a.ogg"] = audio
        bench.recordings.put(row.copy(localUri = "file:///sdcard/a.ogg"))
        assertKept(KeepReason.UNREADABLE)
    }

    @Test fun `not backed up is kept without asking Drive`() {
        bench.onPhone("a.ogg", audio, 1)
        assertKept(KeepReason.NOT_BACKED_UP)
        assertTrue(bench.drive.requests.isEmpty())
    }

    @Test fun `recent calls are kept, up to the exact day`() = runBlocking {
        bench.backedUp("edge.ogg", audio, 1, startedAt = START + Duration.ofDays(70))
        bench.backedUp("recent.ogg", audio, 2, startedAt = START + Duration.ofDays(70).plusSeconds(1))
        bench.backedUp("future.ogg", audio, 3, startedAt = START + Duration.ofDays(400))
        assertEquals(listOf("edge.ogg"), plan().ids())
        assertEquals(2, plan().kept[KeepReason.TOO_RECENT])
        assertEquals("a negative age is not a way around it", 1, plan(days = -500).kept[KeepReason.TOO_RECENT])
    }

    @Test fun `calls without local audio are no candidates`() = runBlocking {
        bench.recordings.put(recording("cloud.ogg", local = null, remote = RemoteCopy("x", "y", 1, START)))
        assertEquals(FreeUpPlan(emptyList(), emptyMap()), plan())
    }

    @Test fun `when the network drops midway the rest is kept`() = runBlocking {
        repeat(20) { bench.backedUp("$it.ogg", audio, it, startedAt = START.plusSeconds(it.toLong())) }
        var answered = 0
        bench.drive.intercept = { if (++answered > 8) FakeDrive.drop() else null }
        val plan = plan()
        assertEquals(8, plan.removable.size)
        assertEquals(mapOf(KeepReason.NOT_CHECKED to 12), plan.kept)
        // 8 answered, and at most the 4 checks under way when it dropped. OkHttp may repeat a request, so files are counted.
        assertTrue("Drive is not asked about the rest", bench.drive.requests.distinct().size <= 12)
    }

    @Test fun `without a sign-in everything is kept`() {
        bench.backedUp("a.ogg", audio, 1)
        bench.auth.failure = DriveException(BackupProblem.NEEDS_SIGN_IN, "")
        assertKept(KeepReason.NOT_CHECKED)
    }

    @Test fun `a server error or a strange answer keeps that file only`() = runBlocking {
        bench.backedUp("a.ogg", audio, 1)
        bench.backedUp("b.ogg", audio, 2)
        bench.backedUp("c.ogg", audio, 3)
        bench.drive.intercept = { r ->
            when (r.url.encodedPath.substringAfterLast('/')) {
                "drive-1" -> FakeDrive.error(500, "backendError")
                "drive-2" -> FakeDrive.ok("<html>")
                else -> null
            }
        }
        val plan = plan()
        assertEquals(listOf("c.ogg"), plan.ids())
        assertEquals(mapOf(KeepReason.NOT_CHECKED to 2), plan.kept)
    }

    @Test fun `a plan stops at one dialog's worth, oldest first`() = runBlocking {
        repeat(10) { bench.backedUp("$it.ogg", audio, it, startedAt = START.minusSeconds(it.toLong())) }
        bench.drive.files.first { it.id == "drive-9" }.trashed = true // one refused does not use up a place
        // The others wait for its verdict: once there are enough of them, the plan would end without it.
        val refused = CountDownLatch(1)
        bench.phone.onOpen = { check(refused.await(30, TimeUnit.SECONDS)) { "no verdict on the refused one" } }
        val plan = manager(batch = 3).verify(30).onEach { if (it.checked == 1) refused.countDown() }.toList().last().plan!!
        assertEquals(3, plan.removable.size)
        assertTrue(plan.ids().all { it[0] in '3'..'8' })
        assertEquals(mapOf(KeepReason.MISSING_IN_DRIVE to 1), plan.kept)
    }

    @Test fun `the dialog gets exactly the plan`() = runBlocking {
        bench.phone.dialog = dialog()
        bench.backedUp("a.ogg", audio, 1)
        bench.onPhone("b.ogg", audio, 2)
        val manager = manager()
        assertSame(bench.phone.dialog, manager.deleteRequest(plan(manager = manager)))
        assertEquals(listOf(bench.recordings.row("a.ogg").localUri), bench.phone.requested)
    }

    @Test fun `part of the latest plan is accepted, and more than it is not`() = runBlocking {
        bench.phone.dialog = dialog()
        bench.backedUp("a.ogg", audio, 1)
        bench.backedUp("b.ogg", audio, 2, startedAt = START.plusSeconds(60))
        bench.onPhone("c.ogg", audio, 3)
        val manager = manager()
        val plan = plan(days = 0, manager = manager)
        assertEquals(listOf("a.ogg", "b.ogg"), plan.ids())

        manager.deleteRequest(plan.copy(removable = plan.removable.filter { it.id == "b.ogg" }))
        assertEquals(listOf(bench.recordings.row("b.ogg").localUri), bench.phone.requested)
        val more = plan.copy(removable = plan.removable + bench.recordings.row("c.ogg"))
        assertThrows(IllegalArgumentException::class.java) { manager.deleteRequest(more) }
        Unit
    }

    @Test fun `a plan that was not verified gets no dialog`() {
        bench.backedUp("a.ogg", audio, 1)
        val invented = FreeUpPlan(listOf(bench.recordings.row("a.ogg")), emptyMap())
        assertThrows(IllegalArgumentException::class.java) { manager().deleteRequest(invented) }
        assertThrows(IllegalArgumentException::class.java) { manager().deleteRequest(FreeUpPlan(emptyList(), emptyMap())) }
        assertNull(bench.phone.requested)
    }

    private fun dialog() = PendingIntent.getActivity(
        ApplicationProvider.getApplicationContext<Context>(), 0, Intent(), PendingIntent.FLAG_IMMUTABLE,
    )

    @Test fun `an address that now leads to another file is kept`() {
        bench.backedUp("a.ogg", audio, 1)
        bench.phone.names.replaceAll { _, _ -> "b.ogg" }
        assertKept(KeepReason.UNREADABLE)
        bench.phone.names.clear()
        assertKept(KeepReason.UNREADABLE)
    }

    @Test fun `an address that changed hands after the check gets no dialog`() = runBlocking {
        bench.backedUp("a.ogg", audio, 1)
        val manager = manager()
        val plan = plan(manager = manager)
        bench.phone.names.replaceAll { _, _ -> "b.ogg" }
        assertThrows(IllegalArgumentException::class.java) { manager.deleteRequest(plan) }
        assertNull(bench.phone.requested)
    }

    @Test fun `a plan is good for ten minutes from the start of the check`() {
        bench.phone.dialog = dialog()
        bench.backedUp("a.ogg", audio, 1)
        val manager = manager()
        bench.phone.onOpen = { clock = 61_000 } // the check itself takes a minute, which counts
        val plan = runBlocking { plan(manager = manager) }
        clock = 601_000
        manager.deleteRequest(plan)
        clock = 601_001
        assertThrows(IllegalArgumentException::class.java) { manager.deleteRequest(plan) }
    }

    @Test fun `a check that takes too long ends with what it has`() = runBlocking {
        repeat(40) { bench.backedUp("$it.ogg", audio, it) }
        bench.phone.onOpen = { clock += 60_000 }
        val last = manager().verify(30).toList().last()
        assertTrue(last.checked < 40)
        assertEquals(last.checked, last.plan!!.removable.size)
    }

    @Test fun `only what is really gone counts as freed`() = runBlocking {
        bench.backedUp("a.ogg", audio, 1)
        bench.backedUp("b.ogg", audio, 2)
        val manager = manager()
        val plan = plan(manager = manager)
        assertEquals(0L, manager.confirmRemoved(plan))
        assertEquals(0, bench.recordings.scans)
        bench.phone.gone += bench.recordings.row("b.ogg").localUri!!
        assertEquals(1000L, manager.confirmRemoved(plan))
        assertEquals(1, bench.recordings.scans)
    }
}
