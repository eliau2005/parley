package app.parley.drive

import app.parley.core.BackupContent
import app.parley.core.BackupProblem
import app.parley.core.Settings
import app.parley.drive.BackupRunner.Outcome
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TranscriptBackupTest {
    @get:Rule val dir = TemporaryFolder()
    private lateinit var bench: Bench
    private val audio = ByteArray(5_000) { (it * 7).toByte() }
    private val texts get() = bench.drive.transcripts.map { it.bytes.decodeToString() }

    @Before fun setUp() {
        bench = Bench(dir.root)
        bench.onPhone("a.ogg", audio, 1)
        bench.transcripts.say("a.ogg", "hello")
    }
    @After fun tearDown() = bench.drive.server.close()

    private suspend fun choose(content: BackupContent) = bench.settings.update { Settings(backupEnabled = true, backupContent = content) }

    @Test fun `each choice sends what it says and nothing else`() = runBlocking {
        assertEquals(Outcome.FINISHED, bench.run())
        assertEquals("recordings only, as it was before there was a choice", 1 to 0, bench.drive.recordings.size to bench.drive.transcripts.size)

        bench.onPhone("b.ogg", audio + 1, 2)
        choose(BackupContent.TRANSCRIPTS)
        assertEquals(Outcome.FINISHED, bench.run())
        assertEquals(1 to 1, bench.drive.recordings.size to bench.drive.transcripts.size)
        assertNull(bench.recordings.row("b.ogg").remote)
        assertNotNull(bench.status.state.value.lastSuccessAt)

        choose(BackupContent.BOTH)
        bench.transcripts.say("b.ogg", "bye")
        assertEquals(Outcome.FINISHED, bench.run())
        assertEquals(2 to 2, bench.drive.recordings.size to bench.drive.transcripts.size)
        val state = bench.status.state.value
        assertEquals("one transcript and one recording", 2 to 2, state.done to state.total)
    }

    @Test fun `a transcript is next to its recording and named after it`() = runBlocking {
        choose(BackupContent.BOTH)
        bench.run()
        val recording = bench.drive.recordings.single()
        val transcript = bench.drive.transcripts.single()
        assertEquals(recording.parents, transcript.parents)
        assertEquals(recording.name + ".parley.json", transcript.name)
        assertEquals("application/json", transcript.type)
    }

    @Test fun `a corrected transcript replaces its file, and an unchanged one is not sent again`() = runBlocking {
        choose(BackupContent.TRANSCRIPTS)
        bench.run()
        val id = bench.drive.transcripts.single().id
        bench.run()
        assertEquals(0, bench.drive.count("PATCH"))

        bench.transcripts.say("a.ogg", "hello there")
        bench.run()
        assertEquals(listOf("Dana: hello there"), texts)
        assertEquals(id, bench.drive.transcripts.single().id)

        bench.recordings.put(bench.recordings.row("a.ogg").copy(contactName = "Noa"))
        bench.run()
        assertEquals(listOf("Noa: hello there"), texts)
    }

    @Test fun `no second file while the search lags, nor after a reinstall`() = runBlocking {
        choose(BackupContent.TRANSCRIPTS)
        bench.drive.searchLags = true
        bench.run()
        bench.transcripts.say("a.ogg", "corrected")
        bench.run()
        assertEquals(listOf("Dana: corrected"), texts)

        bench.drive.searchLags = false
        bench.run()
        assertTrue("found by the search, so no longer remembered", bench.store.memory.newTranscripts.isEmpty())
        bench.run()
        assertEquals(1, bench.drive.transcripts.size)
    }

    @Test fun `a file the user put in the trash stays there, and a new one is made`() = runBlocking {
        choose(BackupContent.TRANSCRIPTS)
        bench.run()
        bench.drive.transcripts.single().trashed = true
        bench.run()
        assertEquals(1, bench.drive.transcripts.size)
        assertEquals(1, bench.drive.files.count { it.trashed })
    }

    @Test fun `transcripts do not appear as calls, nor count as a recording's backup`() = runBlocking {
        choose(BackupContent.TRANSCRIPTS)
        bench.run()
        bench.recordings.rows.value = emptyMap()
        bench.reconciler.reconcile()
        assertTrue(bench.recordings.rows.value.isEmpty())
    }

    @Test fun `one that Drive refuses does not hold up the others, and is tried again`() = runBlocking {
        choose(BackupContent.TRANSCRIPTS)
        bench.onPhone("b.ogg", audio, 2)
        bench.transcripts.say("b.ogg", "bye")
        var refused = 0
        bench.drive.intercept = { r ->
            if (r.method == "POST" && r.url.encodedPath.startsWith("/upload") && refused++ == 0) FakeDrive.error(400, "bad") else null
        }
        assertEquals(Outcome.TRY_AGAIN, bench.run())
        assertEquals(BackupProblem.OTHER, bench.status.state.value.problem)
        assertEquals(1, bench.drive.transcripts.size)
        assertEquals(Outcome.FINISHED, bench.run())
        assertEquals(2, bench.drive.transcripts.size)
    }

    @Test fun `changing the choice stops what is no longer wanted`() = runBlocking {
        choose(BackupContent.BOTH)
        bench.onPhone("b.ogg", audio + 1, 2, startedAt = START.plusSeconds(60))
        bench.recordings.onSetRemote = { bench.settings.settings.value = Settings(backupEnabled = true, backupContent = BackupContent.TRANSCRIPTS) }
        bench.run()
        assertEquals(1, bench.drive.recordings.size)
    }
}
