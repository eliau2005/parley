package app.parley

import androidx.lifecycle.SavedStateHandle
import app.parley.call.CallViewModel
import app.parley.call.SavedFile
import app.parley.core.CallApp
import app.parley.core.Direction
import app.parley.core.Engine
import app.parley.core.ReadTranscript
import app.parley.core.Recording
import app.parley.core.RecordingsFolder
import app.parley.core.Speaker
import app.parley.core.Transcript
import app.parley.core.TranscriptStatus
import app.parley.core.Turn
import app.parley.export.ExportProblem
import app.parley.export.StoredLedger
import app.parley.export.TranscriptFile
import app.parley.fake.FakeAppGraph
import app.parley.settings.SettingsViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ExportTest {
    @get:Rule val main = MainDispatcherRule()

    private val folder = "content://folders/Exports"
    private val call1 = TranscriptFile.nameOf("call-1.ogg")
    private val transcribed = listOf(1, 4, 6, 7, 9).map { TranscriptFile.nameOf("call-$it.ogg") }

    private fun TestScope.graph() = FakeAppGraph(RuntimeEnvironment.getApplication(), backgroundScope)
    private val FakeAppGraph.files get() = exported.folders.getValue(folder)
    private suspend fun FakeAppGraph.exportAll() { export.turnOn(folder, includeExisting = true); assertTrue(export.run()) }
    private suspend fun FakeAppGraph.firstLine(id: String = "call-1.ogg") = transcripts.get(id)!!.turns[0]
    private suspend fun FakeAppGraph.edit(text: String, id: String = "call-1.ogg") =
        firstLine(id).let { transcripts.editTurn(id, it.startMs, it.text, text) }
    private fun spoken(file: String?) = Json.parseToJsonElement(file!!).jsonObject.getValue("transcript").jsonObject
        .getValue("segments").jsonArray.map { line -> line.jsonObject.let { it.getValue("speaker").jsonPrimitive.content to it.getValue("text").jsonPrimitive.content } }

    private val recording = Recording(
        id = "20261224_143205_in_whatsapp.ogg", startedAt = Instant.parse("2026-12-24T12:32:05Z"), direction = Direction.INCOMING,
        app = CallApp.WHATSAPP, contactName = "Dana", number = null, durationMs = 94_000, sizeBytes = 1, localUri = null, remote = null,
        transcriptStatus = TranscriptStatus.DONE,
    )
    private val transcript = Transcript(
        recording.id,
        listOf(Turn(800, 2_410, Speaker.OTHER, "היי, \"מה\" נשמע?"), Turn(2_900, 4_000, Speaker.ME, "Good", original = "Could")),
        Engine.ON_DEVICE, "zipformer2-66m-he", Instant.parse("2026-12-24T12:40:00Z"),
    )

    /** docs/TRANSCRIPT-FILES.md promises exactly this to other apps. A change here needs a look at its rules first. */
    @Test fun `the format is the documented one`() {
        val file = TranscriptFile.of(recording, transcript)
        assertEquals("20261224_143205_in_whatsapp.ogg.parley.json", file.name)
        assertEquals(
            """
            {
              "format": "parley-transcript",
              "version": 1,
              "recording": {
                "id": "20261224_143205_in_whatsapp.ogg",
                "fileName": "20261224_143205_in_whatsapp.ogg",
                "startedAt": "2026-12-24T14:32:05+02:00",
                "durationMs": 94000,
                "direction": "incoming",
                "app": "whatsapp",
                "otherParty": {
                  "name": "Dana",
                  "number": null
                }
              },
              "transcript": {
                "engine": "on_device",
                "model": "zipformer2-66m-he",
                "createdAt": "2026-12-24T12:40:00Z",
                "edited": true,
                "segments": [
                  {
                    "speaker": "other",
                    "startMs": 800,
                    "endMs": 2410,
                    "text": "היי, \"מה\" נשמע?"
                  },
                  {
                    "speaker": "me",
                    "startMs": 2900,
                    "endMs": 4000,
                    "text": "Good",
                    "original": "Could"
                  }
                ]
              }
            }
            """.trimIndent(),
            file.bytes.decodeToString(),
        )
    }

    private val restored = TranscriptFile.Format
    private fun read(text: String) = restored.read(text.toByteArray())
    private val written get() = TranscriptFile.of(recording, transcript).bytes.decodeToString()

    @Test fun `a file gives back everything that was in the transcript`() {
        val calls = CallApp.entries.map { recording.copy(app = it) } + Direction.entries.map { recording.copy(direction = it) } +
            recording.copy(contactName = null, number = "+14155550123") + recording.copy(id = "call.ogg", startedAt = Instant.ofEpochMilli(1_766_000_000_123))
        val texts = listOf(
            transcript, transcript.copy(engine = Engine.GEMINI, model = "g", createdAt = Instant.ofEpochMilli(1_766_000_000_987)),
            transcript.copy(turns = Speaker.entries.mapIndexed { i, s -> Turn(i * 10L, i * 10L + 5, s, "line $i\n\"\u200f") }),
        )
        for (call in calls) for (text in texts) {
            val own = text.copy(recordingId = call.id)
            assertEquals(
                ReadTranscript.Whole(call.copy(sizeBytes = 0, transcriptStatus = TranscriptStatus.NONE), own),
                restored.read(restored.write(call, own)),
            )
        }
    }

    @Test fun `only corrected lines say what they were before`() {
        assertEquals(1, Regex("\"original\"").findAll(written).count())
        assertFalse("original" in TranscriptFile.of(recording, transcript.copy(turns = transcript.turns.take(1))).bytes.decodeToString())
    }

    @Test fun `corrections in a file from before lines had an original are still corrections`() {
        val old = written.replace(Regex(""",\s*"original": "Could""""), "")
        val turns = (read(old) as ReadTranscript.Whole).transcript.turns
        assertEquals(transcript.turns.map { it.text }, turns.map { it.text })
        assertTrue(turns.all { it.original == it.text })
    }

    @Test fun `fields and values added later are accepted, a higher version and an unknown engine are not`() {
        val whole = read(written) as ReadTranscript.Whole
        assertEquals(whole, read(written.replace("\"edited\"", "\"mood\": {\"a\": [1]}, \"edited\"")))
        val later = read(written.replace("\"other\"", "\"voice_3\"").replace("\"whatsapp\"", "\"pigeon\"").replace("\"incoming\"", "\"conference\"")) as ReadTranscript.Whole
        assertEquals(CallApp.OTHER to Direction.UNKNOWN, later.call.app to later.call.direction)
        assertEquals(listOf(Speaker.UNKNOWN, Speaker.ME), later.transcript.turns.map { it.speaker })
        assertEquals(ReadTranscript.TooNew, read(written.replace("on_device", "cloud_9")))
        assertEquals(ReadTranscript.TooNew, read("""{"format": "parley-transcript", "version": 2, "call": 7}"""))
    }

    @Test fun `what is not a whole file of ours is damaged, and never an exception`() {
        val broken = listOf(
            "", " ", "null", "[]", "{}", "not json", """{"format": "other", "version": 1}""", """{"format": "parley-transcript"}""",
            """{"format": "parley-transcript", "version": 0}""", """{"format": "parley-transcript", "version": 99999999999}""",
            written.replace("2026-12-24T12:40:00Z", "yesterday"), written.replace("2026-12-24T12:40:00Z", "+999999999-01-01T00:00:00Z"),
            written.replace("2026-12-24T14:32:05+02:00", "2026-12-24T14:32:05"), written.replace("\"startMs\": 800", "\"startMs\": -1"),
            written.replace("\"durationMs\": 94000", "\"durationMs\": \"long\""), written.replace("\"model\"", "\"modal\""),
            written.replace("\"id\": \"20261224_143205_in_whatsapp.ogg\"", "\"id\": \"\""),
            written.replace(Regex("\"segments\": \\[.*]", RegexOption.DOT_MATCHES_ALL), "\"segments\": []"),
        ) + (1 until written.length step 7).map { written.take(it) }
        broken.forEach { assertEquals(it, ReadTranscript.Damaged, read(it)) }
        assertEquals(ReadTranscript.Damaged, restored.read(written.toByteArray(Charsets.UTF_16)))
        assertEquals(ReadTranscript.Damaged, restored.read(ByteArray(50) { 0xC3.toByte() }))
    }

    @Test fun `every word of the format is documented`() {
        val document = java.io.File("../docs/TRANSCRIPT-FILES.md").readText()
        val words = CallApp.entries.map { recording.copy(app = it) to transcript }.map { (call, text) -> word(call, text, "recording", "app") } +
            Engine.entries.map { word(recording, transcript.copy(engine = it), "transcript", "engine") } +
            Direction.entries.map { word(recording.copy(direction = it), transcript, "recording", "direction") } +
            Speaker.entries.map { speaker ->
                spoken(TranscriptFile.of(recording, transcript.copy(turns = listOf(Turn(0, 1, speaker, "x")))).bytes.decodeToString())[0].first
            }
        assertEquals(CallApp.entries.size + Engine.entries.size + Direction.entries.size + Speaker.entries.size, words.size)
        words.forEach { assertTrue(it, "`$it`" in document) }
    }

    private fun word(call: Recording, text: Transcript, part: String, key: String) =
        Json.parseToJsonElement(TranscriptFile.of(call, text).bytes.decodeToString()).jsonObject.getValue(part).jsonObject.getValue(key).jsonPrimitive.content

    @Test fun `a name without a time gets the phone's own offset`() {
        val file = TranscriptFile.of(recording.copy(id = "call.ogg"), transcript).bytes.decodeToString()
        val written = Regex("\"startedAt\": \"(.+)\"").find(file)!!.groupValues[1]
        assertEquals(recording.startedAt, java.time.OffsetDateTime.parse(written).toInstant())
    }

    @Test fun `off at first, and then nothing is written`() = runTest {
        val graph = graph()
        assertFalse(graph.export.state.first().on)
        assertTrue(graph.export.run())
        graph.export.check()
        assertEquals(emptyList<String>() to 0, graph.exported.writes to graph.exportRuns.asked)
    }

    @Test fun `with the transcripts there are, each one gets a file, once`() = runTest {
        val graph = graph()
        graph.exportAll()
        assertEquals(transcribed.toSet(), graph.files.keys)
        graph.export.run()
        assertEquals("nothing changed, so nothing is written", transcribed.size, graph.exported.writes.size)
        val state = graph.export.state.first()
        assertEquals(Triple(true, "Exports", null), Triple(state.on, state.folderName, state.problem))
    }

    @Test fun `without them, only what is transcribed from now on`() = runTest {
        val graph = graph()
        graph.export.turnOn(folder, includeExisting = false)
        graph.export.run()
        graph.edit("Corrected")
        graph.export.run()
        assertEquals("an old one stays out, also when it is corrected", emptySet<String>(), graph.files.keys)

        val old = graph.transcripts.get("call-1.ogg")!!
        graph.transcripts.save(old.copy(createdAt = old.createdAt.plusSeconds(60)))
        graph.transcripts.save(old.copy(recordingId = "call-3.ogg"))
        graph.export.run()
        assertEquals("transcribed again, or for the first time", setOf(call1, TranscriptFile.nameOf("call-3.ogg")), graph.files.keys)
    }

    @Test fun `the file follows the text, the speakers, the contact and a new transcript`() = runTest {
        val graph = graph()
        graph.exportAll()
        fun written() = graph.exported.writes.drop(transcribed.size)

        graph.edit("Corrected")
        graph.export.run()
        assertEquals("other" to "Corrected", spoken(graph.files[call1])[0])

        graph.transcription.swapSpeakers("call-1.ogg")
        graph.export.run()
        assertEquals("me" to "Corrected", spoken(graph.files[call1])[0])

        graph.recordings.pinContact("call-1.ogg", "Dana", "0521234567")
        graph.export.run()
        assertTrue("\"Dana\"" in graph.files.getValue(call1))

        graph.transcripts.save(Transcript("call-1.ogg", listOf(Turn(0, 1, Speaker.ME, "New")), Engine.GEMINI, "g", Instant.now()))
        graph.export.run()
        assertEquals(listOf("me" to "New"), spoken(graph.files[call1]))
        assertEquals("no other file was touched", List(4) { call1 }, written())
    }

    @Test fun `a change asks for a run by itself, a row of them only now and then`() = runTest {
        val graph = graph()
        backgroundScope.launch { graph.export.watch() }
        graph.export.turnOn(folder, includeExisting = true)
        runCurrent()
        val before = graph.exportRuns.asked
        advanceTimeBy(60_000)
        assertEquals("what is there at first is no change", before, graph.exportRuns.asked)
        repeat(20) { graph.edit("Corrected $it"); runCurrent() }
        assertEquals(before + 1, graph.exportRuns.asked)
        advanceTimeBy(16_000)
        assertEquals("the last ones are not forgotten", before + 2, graph.exportRuns.asked)
        advanceTimeBy(16_000)
        graph.recordings.pinContact("call-1.ogg", "Dana", null)
        runCurrent()
        assertEquals(before + 3, graph.exportRuns.asked)
        graph.export.turnOff()
        advanceTimeBy(16_000)
        graph.edit("Not exported")
        runCurrent()
        assertEquals(before + 3, graph.exportRuns.asked)
    }

    @Test fun `lost access is said once, and choosing the folder again goes on from there`() = runTest {
        val graph = graph()
        graph.exportAll()
        graph.exported.access.clear()
        graph.edit("While there was no access")
        assertTrue("trying again by itself would not help", graph.export.run())
        graph.export.run()
        assertEquals(listOf(ExportProblem.NO_ACCESS), graph.exportProblems)
        assertEquals(ExportProblem.NO_ACCESS, graph.export.state.first().problem)
        assertEquals("the transcript is untouched", "While there was no access", graph.firstLine().text)

        graph.export.moveTo(folder)
        graph.export.run()
        assertEquals("While there was no access", spoken(graph.files[call1])[0].second)
        assertEquals("only the one that changed", transcribed.size + 1, graph.exported.writes.size)
        assertEquals(listOf(ExportProblem.NO_ACCESS, null), graph.exportProblems)
    }

    @Test fun `a deleted folder is said, and filled again when it is back`() = runTest {
        val graph = graph()
        graph.exportAll()
        graph.exported.folders.clear()
        assertFalse("it may be on a card that comes back", graph.export.run())
        assertEquals(ExportProblem.FOLDER_GONE, graph.export.state.first().problem)
        graph.exported.folders[folder] = mutableMapOf()
        assertTrue(graph.export.run())
        assertEquals(transcribed.toSet(), graph.files.keys)
        assertNull(graph.export.state.first().problem)
    }

    @Test fun `a full disk stops the run, and the next one writes the rest`() = runTest {
        val graph = graph()
        graph.export.turnOn(folder, includeExisting = true)
        graph.exported.failure = { if (graph.exported.writes.size >= 2) ExportProblem.NO_SPACE else null }
        val before = graph.transcripts.all.value
        assertFalse(graph.export.run())
        assertEquals(2 to ExportProblem.NO_SPACE, graph.files.size to graph.export.state.first().problem)
        assertEquals(before, graph.transcripts.all.value)
        graph.exported.failure = { null }
        assertTrue(graph.export.run())
        assertEquals("none was written twice", transcribed.toSet() to 5, graph.files.keys.toSet() to graph.exported.writes.size)
    }

    @Test fun `one file that cannot be written does not hold up the others`() = runTest {
        val graph = graph()
        graph.export.turnOn(folder, includeExisting = true)
        graph.exported.failure = { if (it == call1) ExportProblem.OTHER else null }
        assertFalse(graph.export.run())
        assertEquals(transcribed.toSet() - call1, graph.files.keys)
        assertEquals(ExportProblem.OTHER, graph.export.state.first().problem)
    }

    @Test fun `turning it off keeps the files and gives the folder back`() = runTest {
        val graph = graph()
        graph.settings.update { it.readingFrom(RecordingsFolder("Exports")) }
        val before = graph.settings.current()
        graph.exportAll()
        SettingsViewModel(graph).turnOffExport()
        runCurrent()
        assertEquals("where calls are read from is another matter, also when it is the same folder", before, graph.settings.current())
        assertEquals(transcribed.toSet(), graph.files.keys)
        assertEquals(emptySet<String>(), graph.exported.access)
        assertNull(graph.settings.current().exportFolder)
        graph.edit("Later")
        graph.export.run()
        assertEquals(transcribed.size, graph.exported.writes.size)
    }

    @Test fun `another folder gets the same files, and the old one keeps its own`() = runTest {
        val graph = graph()
        val old = graph.transcripts.get("call-1.ogg")!!
        graph.export.turnOn(folder, includeExisting = false)
        graph.transcripts.save(old.copy(recordingId = "call-3.ogg"))
        graph.export.run()
        SettingsViewModel(graph).moveExport("content://folders/Second")
        runCurrent()
        graph.export.run()
        assertEquals(setOf("content://folders/Second"), graph.exported.access)
        assertEquals(graph.files, graph.exported.folders["content://folders/Second"])
        assertEquals("older transcripts stay out of it", 1, graph.files.size)
    }

    @Test fun `when the ledger cannot be written, nothing is exported that was left out`() = runTest {
        val graph = graph()
        graph.exportLedger.full = true
        graph.export.turnOn(folder, includeExisting = false)
        assertNull(graph.settings.current().exportFolder)
        assertEquals(emptySet<String>() to listOf(ExportProblem.NO_SPACE), graph.exported.access to graph.exportProblems)

        graph.exportLedger.full = false
        graph.exportAll()
        graph.exportLedger.full = true
        graph.export.moveTo("content://folders/Second")
        assertEquals("the old folder stays", folder to setOf(folder), graph.settings.current().exportFolder to graph.exported.access)
        assertEquals(ExportProblem.NO_SPACE, graph.export.state.first().problem)
    }

    @Test fun `one call by hand, with automatic export off`() = runTest {
        val graph = graph()
        val viewModel = main.use(CallViewModel(graph, "call-1.ogg", SavedStateHandle()))
        viewModel.saveAsFile("mine.json")
        assertEquals(SavedFile(null), viewModel.savedFile.first { it != null })
        assertEquals(graph.firstLine().text, spoken(graph.exported.folders.getValue("")["mine.json"])[0].second)
        viewModel.savedFileShown()
        graph.exported.failure = { ExportProblem.NO_SPACE }
        viewModel.saveAsFile("mine.json")
        assertEquals(SavedFile(ExportProblem.NO_SPACE), viewModel.savedFile.first { it != null })
    }

    @Test fun `the ledger remembers across restarts`() {
        val context = RuntimeEnvironment.getApplication()
        StoredLedger(context).run {
            restart(mapOf("old.ogg" to 5L))
            setWritten("a.ogg", "1")
            setWritten("a.ogg", "2")
            problem = ExportProblem.NO_SPACE
        }
        val again = StoredLedger(context)
        assertEquals(mapOf("a.ogg" to "2") to mapOf("old.ogg" to 5L), again.written() to again.skipped())
        assertEquals(ExportProblem.NO_SPACE, again.problem)
        again.forgetWritten()
        again.problem = null
        assertEquals(emptyMap<String, String>() to 1, again.written() to again.skipped().size)
        assertNull(StoredLedger(context).problem)
        again.restart(emptyMap())
        assertEquals(0, again.skipped().size)
    }
}
