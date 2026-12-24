package app.parley.drive

import app.parley.core.AudioLocation
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ReconcilerTest {
    @get:Rule val dir = TemporaryFolder()
    private lateinit var bench: Bench
    private val audio = ByteArray(1000) { it.toByte() }

    @Before fun setUp() { bench = Bench(dir.root) }
    @After fun tearDown() = bench.drive.server.close()

    @Test fun `a call known only to Drive joins the library`() = runBlocking {
        val original = recording("a.ogg", name = "דנה")
        bench.drive.add("f", audio, RecordingFile.properties(original))
        bench.reconciler.reconcile()
        val row = bench.recordings.row("a.ogg")
        assertEquals(original.copy(localUri = null, sizeBytes = 1000, remote = row.remote), row)
        assertEquals(AudioLocation.CLOUD_ONLY, row.location)
    }

    @Test fun `a copy found in Drive is set only when the phone has no audio`() = runBlocking {
        bench.onPhone("a.ogg", audio, 1)
        bench.recordings.put(recording("b.ogg", local = null))
        bench.drive.add("f", audio, RecordingFile.properties(recording("a.ogg")))
        bench.drive.add("g", audio, RecordingFile.properties(recording("b.ogg")))
        bench.reconciler.reconcile()
        assertNull(bench.recordings.row("a.ogg").remote)
        assertEquals("g", bench.recordings.row("b.ogg").remote?.fileId)
    }

    @Test fun `a copy is kept only with the stored checksum`() = runBlocking {
        bench.backedUp("same.ogg", audio, 1)
        bench.backedUp("changed.ogg", audio, 2).md5 = "0".repeat(32)
        bench.backedUp("none.ogg", audio, 3).md5 = null
        bench.backedUp("never.ogg", audio, 4).md5 = null
        bench.recordings.put(bench.recordings.row("never.ogg").let { it.copy(remote = it.remote!!.copy(md5 = null)) })
        bench.reconciler.reconcile()
        assertEquals(listOf("same.ogg"), bench.recordings.rows.value.values.filter { it.remote != null }.map { it.id })
    }

    @Test fun `another file with the same id does not replace the stored one`() = runBlocking {
        bench.backedUp("a.ogg", audio, 1).trashed = true
        bench.drive.add("other", audio, RecordingFile.properties(recording("a.ogg")))
        bench.reconciler.reconcile()
        assertNull(bench.recordings.row("a.ogg").remote)
    }

    @Test fun `trashed and deleted copies stop counting`() = runBlocking {
        bench.backedUp("a.ogg", audio, 1).trashed = true
        bench.drive.files -= bench.backedUp("b.ogg", audio, 2)
        bench.backedUp("c.ogg", audio, 3)
        bench.reconciler.reconcile()
        assertNull(bench.recordings.row("a.ogg").remote)
        assertNull(bench.recordings.row("b.ogg").remote)
        assertNotNull(bench.recordings.row("c.ogg").remote)
    }

    @Test fun `a search that lags clears nothing`() = runBlocking {
        bench.backedUp("a.ogg", audio, 1)
        bench.drive.searchLags = true
        bench.reconciler.reconcile()
        assertNotNull(bench.recordings.row("a.ogg").remote)
    }

    @Test fun `a list that fails on its second page changes nothing`() {
        bench.drive.pageSize = 1
        bench.backedUp("a.ogg", audio, 1)
        bench.backedUp("b.ogg", audio, 2)
        bench.backedUp("c.ogg", audio, 3).trashed = true
        bench.drive.add("f", audio, RecordingFile.properties(recording("new.ogg")))
        val before = bench.recordings.rows.value
        bench.drive.intercept = { r -> FakeDrive.drop().takeIf { r.url.queryParameter("pageToken") != null } }
        assertThrows(DriveException::class.java) { runBlocking { bench.reconciler.reconcile() } }
        assertEquals(before, bench.recordings.rows.value)
    }

    @Test fun `files of other apps are ignored`() = runBlocking {
        bench.drive.add("rb", audio, mapOf("src" to "20261210_113000_in.ogg"))
        // Even one that carries our type but no id.
        bench.drive.add("odd", audio, mapOf(RecordingFile.TYPE to RecordingFile.TYPE_RECORDING))
        bench.reconciler.reconcile()
        assertTrue(bench.recordings.rows.value.isEmpty())
        assertTrue(bench.drive.requests.all { it.startsWith("GET") })
    }

    @Test fun `a copy of another size is no backup of the phone's file`() = runBlocking {
        val file = bench.backedUp("a.ogg", audio, 1)
        file.size = 500
        bench.reconciler.reconcile()
        assertNull(bench.recordings.row("a.ogg").remote)
    }

    @Test fun `of two copies the known one stays, else the newest wins`() = runBlocking {
        val props = RecordingFile.properties(recording("a.ogg"))
        bench.recordings.put(recording("a.ogg", local = null))
        bench.drive.add("newer", audio, props, created = "2026-12-02T10:00:00Z")
        bench.drive.add("older", audio, props)
        bench.reconciler.reconcile()
        assertEquals("newer", bench.recordings.row("a.ogg").remote?.fileId)

        bench.recordings.put(bench.recordings.row("a.ogg").let { it.copy(remote = it.remote!!.copy(fileId = "older")) })
        bench.reconciler.reconcile()
        assertEquals("older", bench.recordings.row("a.ogg").remote?.fileId)
    }
}
