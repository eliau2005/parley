package app.parley.drive

import app.parley.core.AudioLocation
import app.parley.core.BackupContent
import app.parley.core.BackupProblem
import app.parley.core.Engine
import app.parley.core.Settings
import app.parley.core.Transcript
import app.parley.drive.BackupRunner.Outcome
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What a new or a second phone does with the transcripts that are in Drive already. */
@RunWith(RobolectricTestRunner::class)
class TranscriptRestoreTest {
    @get:Rule val dir = TemporaryFolder()
    private lateinit var bench: Bench
    private val audio = ByteArray(1_000) { it.toByte() }
    private val drive get() = bench.drive
    private val phone get() = bench.transcripts
    private val later = START.plusSeconds(3_600)
    private val shown get() = bench.status.state.value.restore!!

    @Before fun setUp() {
        bench = Bench(dir.root)
        backUp(BackupContent.BOTH)
    }
    @After fun tearDown() = drive.server.close()

    private fun backUp(content: BackupContent) { bench.settings.settings.value = Settings(backupEnabled = true, backupContent = content) }

    /** As another phone left it there. */
    private fun inDrive(t: Transcript, name: String = "Dana", created: String = "2026-12-01T10:00:00Z", id: String = "t-${t.recordingId}") =
        drive.add(id, FakeFormat.write(recording(t.recordingId, name = name), t), RecordingFile.ofTranscript(recording(t.recordingId), "").appProperties, created)
    private fun audioInDrive(id: String) = drive.add("a-$id", audio, RecordingFile.properties(recording(id)))
    /** The other phone goes on with the same file. */
    private fun FakeDrive.Stored.become(t: Transcript, name: String = "Dana") {
        bytes = FakeFormat.write(recording(t.recordingId, name = name), t)
        md5 = md5(bytes)
    }
    private fun FakeDrive.Stored.text() = bytes.decodeToString().lines()[0].substringAfter(": ")
    private fun save(t: Transcript) { phone.all.value += t.recordingId to t }
    private fun corrected(id: String = "a.ogg", text: String = "corrected") = transcript(id, text, original = "heard")
    private fun writes() = drive.count("PATCH") + drive.count("POST")

    @Test fun `a new phone gets recordings and transcripts, word for word`() = runBlocking {
        audioInDrive("a.ogg")
        val old = corrected().copy(engine = Engine.GEMINI)
        inDrive(old)
        assertNull(bench.reconciler.reconcile())
        assertEquals("corrections, speaker, engine and date", old, phone.all.value["a.ogg"])
        assertEquals(AudioLocation.CLOUD_ONLY, bench.recordings.row("a.ogg").location)
        assertEquals(1 to 1, shown.restored to shown.done)
        assertFalse(shown.running)
        assertTrue("it only reads", drive.requests.all { it.startsWith("GET") })

        val requests = drive.requests.size
        bench.reconciler.reconcile()
        assertEquals("two lists, and nothing read again", requests + 2, drive.requests.size)
        assertEquals(0, shown.total)
        bench.run()
        assertEquals("what was restored is not sent back", 0, writes())
    }

    @Test fun `a transcript without a recording makes a call without audio`() = runBlocking {
        inDrive(corrected(), name = "Noa")
        bench.reconciler.reconcile()
        val call = bench.recordings.row("a.ogg")
        assertEquals("Noa" to AudioLocation.MISSING, call.contactName to call.location)
        assertEquals("corrected", phone.text("a.ogg"))
        // Its recording, backed up by the other phone later on, joins it.
        audioInDrive("a.ogg")
        bench.reconciler.reconcile()
        assertEquals(AudioLocation.CLOUD_ONLY, bench.recordings.row("a.ogg").location)
        assertEquals("corrected", phone.text("a.ogg"))
    }

    @Test fun `no call is in the library before its transcript is`() = runBlocking {
        for (id in listOf("a.ogg", "b.ogg")) { audioInDrive(id); inDrive(corrected(id)) }
        audioInDrive("c.ogg")
        val seen = mutableListOf<Set<String>>()
        phone.beforeRestore = { seen += bench.recordings.rows.value.keys }
        bench.reconciler.reconcile()
        assertEquals(listOf(emptySet(), setOf("a.ogg")), seen)
        assertEquals(setOf("a.ogg", "b.ogg", "c.ogg"), bench.recordings.rows.value.keys)
    }

    /** The backup runs without a restore before it, which is the worst that can happen. */
    @Test fun `a call transcribed again before the restore does not replace the corrected one`() = runBlocking {
        val file = inDrive(corrected())
        bench.onPhone("a.ogg", audio, 1)
        save(transcript("a.ogg", "heard anew", at = later))
        assertFalse(bench.store.memory.restorePending)
        assertEquals(Outcome.FINISHED, bench.run())
        assertEquals("corrected", file.text())
        assertEquals("corrected", phone.text("a.ogg"))
        assertEquals(1, drive.transcripts.size)
    }

    @Test fun `also one that nobody corrected is what counts, until the user has it made again`() = runBlocking {
        val file = inDrive(transcript("a.ogg", "by Gemini", engine = Engine.GEMINI))
        bench.onPhone("a.ogg", audio, 1)
        save(transcript("a.ogg", "heard anew", at = later))
        bench.run()
        assertEquals("by Gemini" to "by Gemini", file.text() to phone.text("a.ogg"))

        save(transcript("a.ogg", "asked for", at = later))
        bench.run()
        assertEquals("asked for", file.text())
    }

    @Test fun `corrections on the phone stay, and go to Drive`() = runBlocking {
        val file = inDrive(transcript("a.ogg", "heard"))
        bench.onPhone("a.ogg", audio, 1)
        save(corrected())
        bench.reconciler.reconcile()
        assertEquals("corrected" to "heard", phone.text("a.ogg") to file.text())
        bench.run()
        assertEquals("corrected" to "corrected", phone.text("a.ogg") to file.text())
        assertEquals(1, drive.transcripts.size)
    }

    @Test fun `corrected on both sides, neither is lost`() = runBlocking {
        val theirs = inDrive(corrected(text = "theirs"))
        bench.onPhone("a.ogg", audio, 1)
        save(corrected(text = "ours"))
        repeat(2) { bench.run(reconcile = true) }
        assertEquals("ours", phone.text("a.ogg"))
        assertEquals("theirs", theirs.text())
        assertEquals(setOf("theirs", "ours"), drive.transcripts.map { it.text() }.toSet())
    }

    @Test fun `two phones in turn build on each other's corrections`() = runBlocking {
        val file = inDrive(transcript("a.ogg", "heard"))
        bench.reconciler.reconcile()
        save(corrected(text = "first"))
        bench.run()
        assertEquals("first", file.text())
        file.become(corrected(text = "second"), name = "Dana from work")
        bench.run()
        assertEquals("second" to "second", phone.text("a.ogg") to file.text())
        assertTrue("the other phone's name for the contact is left alone", file.bytes.decodeToString().startsWith("Dana from work"))
        save(corrected(text = "third"))
        bench.run()
        assertEquals("third", file.text())
        assertEquals(1, drive.transcripts.size)
    }

    @Test fun `a transcript made again on another phone does not take corrections away here`() = runBlocking {
        val file = inDrive(corrected())
        bench.reconciler.reconcile()
        file.become(transcript("a.ogg", "made again", at = later))
        repeat(2) { bench.run(reconcile = true) }
        assertEquals("corrected" to "made again", phone.text("a.ogg") to file.text())
        assertEquals("and they do not fight over the file", 0, drive.count("PATCH"))
    }

    @Test fun `made again on both phones, the later one counts`() = runBlocking {
        for ((here, there) in listOf(1L to 2L, 2L to 1L)) {
            val id = "call-$here.ogg"
            val file = inDrive(transcript(id, "heard"))
            bench.reconciler.reconcile()
            save(transcript(id, "ours", at = later.plusSeconds(here)))
            file.become(transcript(id, "theirs", at = later.plusSeconds(there)))
            bench.run()
            val expected = if (here > there) "ours" else "theirs"
            assertEquals(expected to expected, phone.text(id) to file.text())
        }
    }

    @Test fun `a file changed since the list was made is read before it is replaced`() = runBlocking {
        val file = inDrive(transcript("a.ogg", "heard"))
        bench.reconciler.reconcile()
        save(transcript("a.ogg", "asked for", at = later))
        drive.intercept = { r ->
            // The last moment: after the list, before the question about this one file.
            if (r.url.encodedPath.endsWith(file.id) && file.text() == "heard") file.become(corrected(text = "theirs"))
            null
        }
        assertEquals(Outcome.FINISHED, bench.run())
        assertEquals("theirs" to "theirs", file.text() to phone.text("a.ogg"))
    }

    @Test fun `corrected while it is being restored, the correction stays`() = runBlocking {
        inDrive(corrected(text = "theirs"))
        bench.onPhone("a.ogg", audio, 1)
        save(transcript("a.ogg", "heard"))
        phone.beforeRestore = { save(corrected(text = "just now")) }
        bench.reconciler.reconcile()
        assertEquals("just now", phone.text("a.ogg"))
        assertEquals(0, shown.restored)
    }

    @Test fun `a restore cut short goes on with the rest`() {
        val ids = List(30) { "call-%02d.ogg".format(it) }
        for (id in ids) { audioInDrive(id); inDrive(corrected(id)) }
        var reads = 0
        drive.intercept = { r -> if (r.url.queryParameter("alt") == "media" && ++reads > 25) FakeDrive.drop() else null }
        bench.store.update { it.copy(restorePending = true) }
        runBlocking { assertEquals(Outcome.TRY_AGAIN, bench.run()) }
        assertEquals("only whole calls", ids.take(25).toSet() to ids.take(25).toSet(), bench.recordings.rows.value.keys to phone.all.value.keys)
        assertEquals("and nothing was sent", 0, writes())
        assertTrue(bench.store.memory.restorePending)

        reads = 0
        drive.intercept = { r -> if (r.url.queryParameter("alt") == "media") reads++; null }
        // The process has ended, and an ordinary run finishes the work.
        runBlocking { assertEquals(Outcome.FINISHED, bench.run()) }
        assertEquals(5, reads)
        assertEquals(ids.toSet(), phone.all.value.keys)
        assertFalse(bench.store.memory.restorePending)
        assertEquals(0, writes())
    }

    @Test fun `a run that is stopped adds no call without its transcript`() = runBlocking {
        for (id in listOf("a.ogg", "b.ogg")) { audioInDrive(id); inDrive(corrected(id)) }
        audioInDrive("c.ogg")
        bench.reconciler.reconcile { phone.all.value.isEmpty() }
        assertEquals(setOf("a.ogg"), bench.recordings.rows.value.keys)
    }

    @Test fun `without the memory of what was seen nothing is lost or sent`() = runBlocking {
        val file = inDrive(corrected(), name = "Noa")
        bench.reconciler.reconcile()
        bench.recordings.put(bench.recordings.row("a.ogg").copy(contactName = "Dana"))
        bench.store.update { it.copy(transcripts = emptyMap()) }
        bench.run(reconcile = true)
        assertEquals("corrected" to "corrected", phone.text("a.ogg") to file.text())
        assertEquals(0, writes())
    }

    @Test fun `a damaged file is told of, left as it is, and holds up nothing`() = runBlocking {
        audioInDrive("a.ogg")
        val broken = inDrive(corrected()).also { it.bytes = "{ half of".toByteArray(); it.md5 = md5(it.bytes) }
        inDrive(corrected("b.ogg"))
        // The content is another call's.
        inDrive(corrected("c.ogg")).become(corrected("b.ogg"))
        assertNull(bench.reconciler.reconcile())
        assertEquals(2 to 1, shown.damaged to shown.restored)
        assertEquals(setOf("a.ogg", "b.ogg"), bench.recordings.rows.value.keys)
        assertNull(phone.text("a.ogg"))
        assertFalse("there is nothing to wait for", bench.store.memory.restorePending)

        phone.say("a.ogg", "heard anew")
        bench.run()
        assertEquals("{ half of", broken.bytes.decodeToString())
        assertEquals("the new one has a file of its own", 2, drive.transcripts.count { RecordingFile.transcriptOf(DriveFile(it.id, appProperties = it.props)) == "a.ogg" })
    }

    @Test fun `behind a damaged file an older one still counts`() = runBlocking {
        inDrive(corrected(text = "older"), id = "older")
        inDrive(corrected(), created = "2026-12-05T10:00:00Z").also { it.bytes = ByteArray(3); it.md5 = md5(it.bytes) }
        bench.reconciler.reconcile()
        assertEquals("older", phone.text("a.ogg"))
    }

    @Test fun `a file of a newer version is never replaced`() = runBlocking {
        val newer = inDrive(corrected()).also { it.bytes = "version 2".toByteArray(); it.md5 = md5(it.bytes) }
        bench.onPhone("a.ogg", audio, 1)
        save(corrected(text = "ours"))
        backUp(BackupContent.TRANSCRIPTS)
        assertEquals(Outcome.FINISHED, bench.run(reconcile = true))
        assertEquals(1, shown.tooNew)
        assertEquals("ours", phone.text("a.ogg"))
        assertEquals("version 2", newer.bytes.decodeToString())
        assertEquals(1, drive.transcripts.size)
    }

    @Test fun `one file that Drive refuses is tried again, and the others are restored`() = runBlocking {
        val bad = inDrive(corrected())
        inDrive(corrected("b.ogg"))
        drive.intercept = { r -> if (r.url.encodedPath.endsWith(bad.id)) FakeDrive.error(403, "odd") else null }
        bench.store.update { it.copy(restorePending = true) }
        assertEquals(Outcome.TRY_AGAIN, bench.run())
        assertEquals(BackupProblem.OTHER, bench.status.state.value.problem)
        assertEquals("corrected", phone.text("b.ogg"))
        drive.intercept = { null }
        assertEquals(Outcome.FINISHED, bench.run())
        assertEquals("corrected", phone.text("a.ogg"))
    }

    @Test fun `a list that fails changes nothing`() {
        audioInDrive("a.ogg")
        inDrive(corrected())
        drive.intercept = { r -> FakeDrive.drop().takeIf { "transcript" in r.url.queryParameter("q").orEmpty() } }
        assertThrows(DriveException::class.java) { runBlocking { bench.reconciler.reconcile() } }
        assertTrue(bench.recordings.rows.value.isEmpty())
    }

    @Test fun `transcripts come back also where only recordings are backed up`() = runBlocking {
        backUp(BackupContent.RECORDINGS)
        inDrive(corrected())
        bench.run(reconcile = true)
        assertEquals("corrected", phone.text("a.ogg"))
        save(corrected(text = "again"))
        bench.run()
        assertEquals("and nothing is sent that was not chosen", 0, writes())
    }
}
