package app.parley.drive

import app.parley.core.BackupProblem
import app.parley.core.Settings
import app.parley.drive.BackupRunner.Outcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BackupRunnerTest {
    @get:Rule val dir = TemporaryFolder()
    private lateinit var bench: Bench
    private val audio = ByteArray(300_000) { (it * 7).toByte() }

    @Before fun setUp() { bench = Bench(dir.root) }
    @After fun tearDown() = bench.drive.server.close()

    @Test fun `uploads into a contact folder inside the marked folder`() = runBlocking {
        bench.onPhone("a.ogg", audio, 1)
        assertEquals(Outcome.FINISHED, bench.run())

        val file = bench.drive.recordings.single()
        assertArrayEquals(audio, file.bytes)
        val remote = bench.recordings.row("a.ogg").remote!!
        assertEquals(listOf(file.id, md5(audio), audio.size.toLong()), listOf(remote.fileId, remote.md5, remote.sizeBytes))
        val contact = bench.drive.folders.single { it.id == file.parents.single() }
        assertEquals("Dana · 0521234567", contact.name)
        assertEquals("Parley", bench.drive.folders.single { it.id == contact.parents.single() }.name)
        val state = bench.status.state.value
        assertEquals(listOf(1, 1, false, null), listOf(state.done, state.total, state.running, state.problem))
        assertNotNull(state.lastSuccessAt)
        assertTrue(bench.store.memory.sessions.isEmpty())
    }

    @Test fun `folders are reused and found again without memory, whatever the user calls them`() = runBlocking {
        bench.onPhone("a.ogg", audio, 1)
        bench.run()
        bench.store.update { it.copy(folders = emptyMap()) }
        bench.onPhone("b.ogg", audio + 1, 2)
        bench.run()
        assertEquals(2, bench.drive.folders.size)
        assertEquals(1, bench.drive.recordings.map { it.parents }.distinct().size)
    }

    @Test fun `a folder in the trash is replaced and not revived`() = runBlocking {
        bench.onPhone("a.ogg", audio, 1)
        bench.run()
        bench.drive.folders.forEach { it.trashed = true }
        bench.onPhone("b.ogg", audio + 1, 2)
        bench.run()
        assertEquals(4, bench.drive.folders.size)
        assertEquals(2, bench.drive.folders.count { it.trashed })
    }

    @Test fun `a cut upload goes on from where Drive has it`() = runBlocking {
        bench.onPhone("a.ogg", audio, 1)
        bench.drive.cutUploadAfter = 100_000
        assertEquals(Outcome.FINISHED, bench.run())
        assertArrayEquals(audio, bench.drive.recordings.single().bytes)
        assertEquals(1, bench.drive.count("POST /upload"))
        assertEquals(1, bench.backoffs)
    }

    @Test fun `an upload cut by the end of the process goes on in the next one`() = runBlocking {
        bench.onPhone("a.ogg", audio, 1)
        bench.drive.cutUploadAfter = 100_000
        // The connection also stays away for the question that follows the cut.
        bench.drive.intercept = { r -> FakeDrive.drop().takeIf { r.headers["Content-Range"]?.startsWith("bytes */") == true } }
        assertEquals(Outcome.TRY_AGAIN, bench.run())
        assertEquals(BackupProblem.NO_NETWORK, bench.status.state.value.problem)
        assertNull(bench.recordings.row("a.ogg").remote)

        bench.drive.intercept = { null }
        val restarted = DriveStore(bench.storeFile)
        val copy = Uploader(bench.client, restarted, bench.phone) { }
            .upload(bench.recordings.row("a.ogg"), DriveFolders(bench.client, restarted)) { }
        assertEquals(md5(audio), copy.md5)
        assertEquals(1, bench.drive.count("POST /upload"))
        assertEquals(1, bench.drive.recordings.size)
    }

    @Test fun `a session Drive forgot is started anew`() = runBlocking {
        val r = bench.onPhone("a.ogg", audio, 1)
        val gone = bench.drive.server.url("/session/old").toString()
        bench.store.update { it.copy(sessions = mapOf(r.id to UploadSession(gone, md5(audio), audio.size.toLong()))) }
        assertEquals(Outcome.FINISHED, bench.run())
        assertEquals(1, bench.drive.recordings.size)
    }

    @Test fun `a crash between the upload and the catalogue makes no second file`() = runBlocking {
        bench.onPhone("a.ogg", audio, 1)
        bench.recordings.onSetRemote = { throw IllegalStateException("crash") }
        runCatching { bench.run() }
        assertEquals(1, bench.drive.recordings.size)

        bench.recordings.onSetRemote = {}
        bench.drive.searchLags = true // so that only the remembered session can tell
        assertEquals(Outcome.FINISHED, bench.run())
        assertEquals(1, bench.drive.recordings.size)
        assertNotNull(bench.recordings.row("a.ogg").remote)
    }

    @Test fun `a file already in Drive is recognised after a reinstall`() = runBlocking {
        bench.drive.add("old", audio, RecordingFile.properties(recording("it's.ogg")))
        bench.onPhone("it's.ogg", audio, 1)
        bench.run()
        assertEquals("old", bench.recordings.row("it's.ogg").remote?.fileId)
        assertEquals(0, bench.drive.count("POST"))
    }

    @Test fun `a copy that differs is trashed and not counted`() = runBlocking {
        bench.onPhone("a.ogg", audio, 1)
        bench.drive.corruptUploads = true
        assertEquals(Outcome.TRY_AGAIN, bench.run())
        assertNull(bench.recordings.row("a.ogg").remote)
        assertTrue(bench.drive.recordings.isEmpty())
        assertEquals(BackupProblem.OTHER, bench.status.state.value.problem)

        bench.drive.corruptUploads = false
        assertEquals(Outcome.FINISHED, bench.run())
        assertNotNull(bench.recordings.row("a.ogg").remote)
    }

    @Test fun `a checksum that comes late is waited for`() = runBlocking {
        bench.onPhone("a.ogg", audio, 1)
        bench.drive.intercept = { r -> null.also { if (r.url.encodedPath.startsWith("/session")) bench.drive.checksumDelay = 2 } }
        assertEquals(Outcome.FINISHED, bench.run())
        assertEquals(md5(audio), bench.recordings.row("a.ogg").remote?.md5)
        assertEquals(2, bench.backoffs)
    }

    @Test fun `a checksum that does not come is no reason to trash or to send again`() = runBlocking {
        bench.onPhone("a.ogg", audio, 1)
        bench.drive.checksumDelay = 100
        assertEquals(Outcome.TRY_AGAIN, bench.run())
        assertNull(bench.recordings.row("a.ogg").remote)
        assertEquals(1, bench.drive.recordings.size)

        bench.drive.checksumDelay = 0
        bench.drive.searchLags = true
        assertEquals(Outcome.FINISHED, bench.run())
        assertNotNull(bench.recordings.row("a.ogg").remote)
        assertEquals(1, bench.drive.files.count { "parley_id" in it.props })
    }

    @Test fun `when Drive has every byte but is not finished, it is only asked again`() = runBlocking {
        bench.onPhone("a.ogg", audio, 1)
        bench.drive.finishDelay = 2
        assertEquals(Outcome.FINISHED, bench.run())
        assertArrayEquals(audio, bench.drive.recordings.single().bytes)
        assertEquals(3, bench.drive.count("PUT"))
    }

    @Test fun `an address that now leads to another file is not uploaded`() = runBlocking {
        val r = bench.onPhone("a.ogg", audio, 1)
        bench.phone.names[r.localUri!!] = "b.ogg"
        assertEquals(Outcome.TRY_AGAIN, bench.run())
        assertTrue(bench.drive.requests.isEmpty())
    }

    @Test fun `a recording that grew while it was sent is not counted, and its sound copy is left`() = runBlocking {
        val r = bench.onPhone("a.ogg", audio, 1)
        var opened = 0
        bench.phone.onOpen = { if (++opened == 3) bench.phone.files[r.localUri!!] = audio + 1 }
        assertEquals(Outcome.TRY_AGAIN, bench.run())
        assertNull(bench.recordings.row("a.ogg").remote)
        assertEquals(1, bench.drive.recordings.size)

        assertEquals(Outcome.FINISHED, bench.run())
        assertEquals(md5(audio + 1), bench.recordings.row("a.ogg").remote?.md5)
    }

    @Test fun `a full Drive stops the run and says so`() = runBlocking {
        bench.onPhone("a.ogg", audio, 1)
        bench.onPhone("b.ogg", audio + 1, 2)
        bench.drive.intercept = { r -> FakeDrive.error(403, "storageQuotaExceeded").takeIf { r.url.encodedPath.startsWith("/upload") } }
        assertEquals(Outcome.FINISHED, bench.run())
        assertEquals(BackupProblem.DRIVE_FULL, bench.status.state.value.problem)
        assertEquals(1, bench.drive.count("POST /upload"))
        assertNull(bench.status.state.value.lastSuccessAt)
    }

    @Test fun `one unreadable recording does not hold up the others`() = runBlocking {
        bench.onPhone("a.ogg", audio, 1)
        bench.phone.files.clear()
        bench.onPhone("b.ogg", audio, 2, startedAt = START.plusSeconds(60))
        assertEquals(Outcome.TRY_AGAIN, bench.run())
        assertNotNull(bench.recordings.row("b.ogg").remote)
        assertEquals(BackupProblem.OTHER, bench.status.state.value.problem)
    }

    @Test fun `nothing is sent when backup is off or the account is gone`() = runBlocking {
        bench.onPhone("a.ogg", audio, 1)
        bench.settings.update { Settings(backupEnabled = false) }
        assertEquals(Outcome.FINISHED, bench.run(reconcile = true))
        bench.settings.update { Settings(backupEnabled = true) }
        bench.store.update { DriveMemory() }
        assertEquals(Outcome.FINISHED, bench.run(reconcile = true))
        assertTrue(bench.drive.requests.isEmpty())
    }

    @Test fun `turning backup off or being stopped ends the run after the current recording`() = runBlocking {
        bench.onPhone("a.ogg", audio, 1)
        bench.onPhone("b.ogg", audio + 1, 2, startedAt = START.plusSeconds(60))
        bench.recordings.onSetRemote = { bench.settings.settings.value = Settings(backupEnabled = false) }
        bench.run()
        assertEquals(1, bench.drive.recordings.size)

        bench.settings.update { Settings(backupEnabled = true) }
        bench.runner.run(false) { true }
        assertEquals(1, bench.drive.recordings.size)
    }

    @Test fun `a problem outlives the process until Drive accepts the account again`() = runBlocking {
        fun nextProcess() = BackupStatus(DriveStore(bench.storeFile)).state.value.problem
        bench.onPhone("a.ogg", audio, 1)
        bench.auth.failure = DriveException(BackupProblem.NEEDS_SIGN_IN, "")
        bench.run()
        assertEquals(BackupProblem.NEEDS_SIGN_IN, nextProcess())

        // Nothing to upload proves nothing about the account.
        val row = bench.recordings.row("a.ogg")
        bench.recordings.put(row.copy(localUri = null))
        bench.run()
        assertEquals(BackupProblem.NEEDS_SIGN_IN, bench.status.state.value.problem)
        assertEquals(BackupProblem.NEEDS_SIGN_IN, nextProcess())
        assertNull(bench.status.state.value.lastSuccessAt)

        bench.auth.failure = null
        bench.recordings.put(row)
        bench.run()
        assertNull(bench.status.state.value.problem)
        assertNull(nextProcess())
        assertNotNull(BackupStatus(DriveStore(bench.storeFile)).state.value.lastSuccessAt)
    }

    @Test fun `a lost connection is shown but not kept`() = runBlocking {
        bench.onPhone("a.ogg", audio, 1)
        bench.drive.intercept = { FakeDrive.drop() }
        bench.run()
        assertEquals(BackupProblem.NO_NETWORK, bench.status.state.value.problem)
        assertNull(DriveStore(bench.storeFile).memory.problem)
    }

    @Test fun `needing the user is reported and not retried`() = runBlocking {
        bench.onPhone("a.ogg", audio, 1)
        bench.auth.failure = DriveException(BackupProblem.NOT_CONFIGURED, "")
        assertEquals(Outcome.FINISHED, bench.run())
        assertEquals(BackupProblem.NOT_CONFIGURED, bench.status.state.value.problem)
    }
}
