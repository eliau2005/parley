package app.parley.data

import app.cash.turbine.test
import app.parley.core.CallApp
import app.parley.core.Direction
import app.parley.core.Engine
import app.parley.core.LibraryFilter
import app.parley.core.LibraryStats
import app.parley.core.Recording
import app.parley.core.Speaker
import app.parley.core.Transcript
import app.parley.core.TranscriptStatus
import app.parley.core.Turn
import app.parley.core.WordChange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
class LibraryTest {
    private val library = Library(Dispatchers.IO)
    private val recordings = library.recordings
    private val transcripts = library.transcripts

    @After fun close() = library.db.close()

    private suspend fun add(
        id: String, name: String? = null, number: String? = null, app: CallApp = CallApp.PHONE,
        direction: Direction = Direction.INCOMING, startedAt: Long = id.hashCode().toLong(), local: Boolean = true,
    ) {
        library.db.recordings().insert(
            RecordingEntity(
                id = id, startedAt = startedAt, direction = direction, app = app, contactName = name, number = number,
                partyKey = number ?: name, durationMs = 1, sizeBytes = 10, localUri = if (local) "content://$id" else null,
                remote = null,
            ),
        )
    }

    private suspend fun find(query: String, filter: LibraryFilter = LibraryFilter.ALL, party: String? = null) =
        recordings.library(query, filter, party).first().map { it.recording.id }

    @Test fun `search by name and number`() = runTest {
        add("a", "דנה כהן", "0521234567")
        add("b", "Zoë Smith", "+14155550123")
        listOf("דנ", "כהן דנה", "052", "052-123", "052 123 4567", "+972 52-1234567", "+97252", "00972521", "1234567", "4567", "דנה 052-1")
            .forEach { assertEquals(it, listOf("a"), find(it)) }
        listOf("zoe", "ZOË", "smi", "415 555-0123", "+1 (415)").forEach { assertEquals(it, listOf("b"), find(it)) }
        listOf("נה", "דנה 054", "0529", "דנה smith").forEach { assertEquals(it, emptyList<String>(), find(it)) }
    }

    @Test fun `search Hebrew speech`() = runTest {
        add("a", "דנה")
        library.say("a", "שָׁלוֹם, דיברתי עם הבנק", "ראש צה״ל, תתקשר ל־+972 52-123-4567 מחר", "ובשבוע הבא בבית־ספר")
        listOf("שלום", "שלו", "בנק", "הבנק", "צהל", "צה\"ל", "0521234567", "052 123", "שבוע", "ספר", "בנק מחר", "דנה בנק", "בית-ספר")
            .forEach { assertEquals(it, listOf("a"), find(it)) }
        listOf("נק", "בנק אתמול").forEach { assertEquals(it, emptyList<String>(), find(it)) }
    }

    @Test fun `snippet only when speech is what matched`() = runTest {
        add("a", "דנה")
        library.say("a", "שלום", "דיברתי עם הבנק היום")
        assertEquals("דיברתי עם הבנק היום", recordings.library("בנק").first().single().snippet)
        assertNull(recordings.library("דנה").first().single().snippet)
        assertNull(recordings.library().first().single().snippet)
    }

    @Test fun `hostile queries never fail`() = runTest {
        add("a", "Dana")
        library.say("a", "near or not and")
        listOf(
            "\"", "\"\"", "*", "a*b", "-Dana", "Dana OR", "OR", "AND NOT", "NEAR/2", "(", "))((", "who:Dana", "said:\"x", "'; DROP TABLE recordings;--",
            "%", "_", "\\", "\u0000", "^x", "\uD83D", "😀", "⑴", "+", "0", "00", "א".repeat(100_000), "a ".repeat(10_000), "1-".repeat(5_000),
        ).forEach { find(it) }
        assertEquals("operators are words", listOf("a"), find("NOT OR NEAR"))
        assertEquals("only punctuation is no query", listOf("a"), find("\"*("))
    }

    @Test fun `filters, party and order`() = runTest {
        add("old", "Dana", "0521", startedAt = 1)
        add("new", "Dana", "0521", startedAt = 3, direction = Direction.OUTGOING, app = CallApp.WHATSAPP)
        add("cloud", "Yossi", startedAt = 2, local = false)
        recordings.setRemote("cloud", remote())
        library.say("old", "bank")
        assertEquals(listOf("new", "cloud", "old"), find(""))
        assertEquals(listOf("cloud", "old"), find("", LibraryFilter.INCOMING))
        assertEquals(listOf("new"), find("", LibraryFilter.OUTGOING))
        assertEquals(listOf("new"), find("", LibraryFilter.MESSENGERS))
        assertEquals(listOf("old"), find("", LibraryFilter.TRANSCRIBED))
        assertEquals(listOf("new", "old"), find("", LibraryFilter.NOT_BACKED_UP))
        assertEquals(listOf("cloud"), find("", LibraryFilter.CLOUD_ONLY))
        assertEquals(listOf("new", "old"), find("", party = "0521"))
        assertEquals(listOf("new"), find("dana", LibraryFilter.MESSENGERS, "0521"))
        assertEquals(emptyList<String>(), find("dana", party = "Yossi"))
    }

    @Test fun `parties are grouped by number`() = runTest {
        add("a", "Dana", "0521", startedAt = 1)
        add("b", null, "0521", startedAt = 5)
        add("c", "Yossi", startedAt = 3)
        add("unknown", startedAt = 9)
        val parties = recordings.parties().first()
        assertEquals(listOf("0521", "Yossi"), parties.map { it.key })
        assertEquals("Dana", parties[0].name)
        assertEquals(2, parties[0].calls)
        assertEquals(5, parties[0].lastCallAt.toEpochMilli())
        assertEquals("0521", recordings.get("a")!!.partyKey)
    }

    @Test fun stats() = runTest {
        assertEquals(LibraryStats(0, 0, 0, 0, 0, 0, 0), recordings.stats().first())
        listOf("phone", "both", "silent").forEach { add(it) }
        listOf("cloud", "gone").forEach { add(it, local = false) }
        recordings.setRemote("both", remote())
        recordings.setRemote("cloud", remote())
        library.say("both", "hello")
        library.say("silent")
        assertEquals(
            LibraryStats(
                recordings = 5, localBytes = 30, backedUp = 2, cloudOnly = 1, transcribed = 1, notBackedUp = 2,
                notTranscribed = 2,
            ),
            recordings.stats().first(),
        )
    }

    @Test fun `work queues`() = runTest {
        add("a", startedAt = 1)
        add("b", startedAt = 2)
        add("gone", startedAt = 3, local = false)
        assertEquals(listOf("a", "b"), recordings.pendingBackup().map { it.id })
        recordings.setRemote("a", remote())
        assertEquals(listOf("b"), recordings.pendingBackup().map { it.id })
        assertEquals(remote(), recordings.get("a")!!.remote)
        recordings.setRemote("a", null)
        assertNull(recordings.get("a")!!.remote)

        assertEquals(listOf("b", "a"), recordings.pendingTranscription().map { it.id })
        recordings.setTranscriptStatus("a", TranscriptStatus.RUNNING)
        recordings.setTranscriptStatus("b", TranscriptStatus.FAILED)
        assertEquals(emptyList<String>(), recordings.pendingTranscription().map { it.id })
        recordings.resetInterrupted()
        assertEquals(listOf("a"), recordings.pendingTranscription().map { it.id })
        assertEquals(TranscriptStatus.QUEUED, recordings.get("a")!!.transcriptStatus)
    }

    @Test fun `saving replaces the transcript and its search terms`() = runTest {
        add("a")
        library.say("a", "first", "version", "long")
        library.say("a", "second")
        assertEquals(transcript("a", "second"), transcripts.get("a"))
        assertEquals(emptyList<String>(), find("version"))
        assertEquals(listOf("a"), find("second"))
        assertEquals(TranscriptStatus.DONE, recordings.get("a")!!.transcriptStatus)
    }

    @Test fun `empty transcript is no speech`() = runTest {
        add("a")
        library.say("a")
        assertEquals(TranscriptStatus.NO_SPEECH, recordings.get("a")!!.transcriptStatus)
        assertTrue(transcripts.get("a")!!.turns.isEmpty())
        library.say("a", " ")
        assertEquals(TranscriptStatus.NO_SPEECH, recordings.get("a")!!.transcriptStatus)
    }

    @Test fun `transcript of an unknown recording is refused`() {
        assertThrows(IllegalStateException::class.java) { runTest { library.say("nobody", "hello") } }
        runTest { assertNull(transcripts.get("nobody")) }
    }

    private suspend fun saveSpeakers(vararg speakers: Speaker) = transcripts.save(
        transcript("a", *speakers.map { it.name }.toTypedArray()).let { t ->
            t.copy(turns = t.turns.zip(speakers) { turn, speaker -> turn.copy(speaker = speaker) })
        },
    )

    private suspend fun speakers() = transcripts.get("a")!!.turns.map { it.speaker }

    @Test fun `relabelling speakers`() = runTest {
        add("a")
        saveSpeakers(*Speaker.entries.toTypedArray())
        assertEquals(Speaker.entries, speakers())
        transcripts.relabel("a", mapOf(Speaker.ME to Speaker.OTHER, Speaker.OTHER to Speaker.ME))
        assertEquals(listOf(Speaker.OTHER, Speaker.ME, Speaker.VOICE_1, Speaker.VOICE_2, Speaker.UNKNOWN), speakers())

        saveSpeakers(Speaker.VOICE_1, Speaker.VOICE_2, Speaker.VOICE_1)
        transcripts.relabel("a", mapOf(Speaker.VOICE_1 to Speaker.OTHER, Speaker.VOICE_2 to Speaker.ME))
        assertEquals(listOf(Speaker.OTHER, Speaker.ME, Speaker.OTHER), speakers())
        transcripts.relabel("a", emptyMap())
        assertEquals(listOf(Speaker.OTHER, Speaker.ME, Speaker.OTHER), speakers())
    }

    @Test fun `an unrecognised speaker reads as unknown`() = runTest {
        add("a")
        library.say("a", "hello")
        library.db.transcripts().updateTurns(library.db.transcripts().turns("a").map { it.copy(speaker = "VOICE_9") })
        assertEquals(listOf(Speaker.UNKNOWN), speakers())
    }

    private val old = Transcript(
        "gone", listOf(Turn(0, 900, Speaker.VOICE_2, "קופת גמל", original = "קופת גמד"), Turn(900, 1_500, Speaker.ME, "גמל", null)),
        Engine.GEMINI, "g", Instant.ofEpochMilli(7),
    )
    private fun callOf(id: String) = Recording(
        id, Instant.ofEpochMilli(5), Direction.OUTGOING, CallApp.SIGNAL, "דנה", "0521234567", 1_500, 0, null, null, TranscriptStatus.NONE,
    )

    @Test fun `a restored transcript is what it was, and its call comes with it`() = runTest {
        library.words.learn(WordChange("גמל", "גב״ל"))
        assertTrue(transcripts.restore(callOf("gone"), old, replacing = null))
        assertEquals("learned words are not applied to it", old, transcripts.get("gone"))
        assertEquals(callOf("gone").copy(transcriptStatus = TranscriptStatus.DONE), recordings.get("gone"))
        assertEquals(listOf("gone"), find("קופת"))
        assertEquals(listOf("gone"), find("דנה"))
        assertEquals(emptyList<Recording>(), recordings.pendingTranscription())

        assertEquals("the correction can be taken back", "קופת גמל", transcripts.get("gone")!!.turns[0].text)
        transcripts.editTurn("gone", 0, "קופת גמל", "קופת גמד")
        assertFalse(transcripts.get("gone")!!.edited)
    }

    @Test fun `restoring and saving stop at a transcript they did not expect`() = runTest {
        add("gone", "Noa")
        library.say("gone", "here first")
        val now = transcripts.get("gone")!!
        assertFalse(transcripts.restore(callOf("gone"), old, replacing = null))
        assertFalse(transcripts.save(old) { it == null })
        assertEquals(now, transcripts.get("gone"))
        assertTrue(transcripts.restore(callOf("gone"), old, replacing = now))
        assertEquals(old, transcripts.get("gone"))
        assertEquals("the call in the library stays as it was", "Noa", recordings.get("gone")!!.contactName)
        assertEquals(emptyList<String>(), find("first"))
    }

    @Test fun `an empty transcript never replaces text`() = runTest {
        add("a")
        library.say("a", "the bank")
        recordings.setTranscriptStatus("a", TranscriptStatus.RUNNING)
        listOf(arrayOf(), arrayOf(" ", "\n")).forEach { empty ->
            library.say("a", *empty)
            assertEquals(transcript("a", "the bank"), transcripts.get("a"))
            assertEquals(TranscriptStatus.DONE, recordings.get("a")!!.transcriptStatus)
            assertEquals(listOf("a"), find("bank"))
        }
    }

    @Test fun `flows follow changes`() = runTest {
        add("a", "Dana")
        recordings.library("bank").test {
            assertEquals(0, awaitItem().size)
            library.say("a", "the bank")
            assertEquals("the bank", awaitItem().single().snippet)
            cancelAndIgnoreRemainingEvents()
        }
        transcripts.transcript("a").test {
            assertEquals("the bank", awaitItem()!!.turns.single().text)
            transcripts.relabel("a", mapOf(Speaker.ME to Speaker.OTHER, Speaker.OTHER to Speaker.ME))
            assertEquals(Speaker.OTHER, awaitItem()!!.turns.single().speaker)
        }
        recordings.recording("a").test {
            assertEquals("Dana", awaitItem()!!.contactName)
            recordings.pinContact("a", "Yossi", null)
            assertEquals("Yossi", awaitItem()!!.contactName)
        }
    }

    @Test fun `calls with words are told again after every change to a transcript`() = runTest {
        add("a.ogg")
        add("b.ogg")
        transcripts.withWords().test {
            assertEquals(emptyList<String>(), awaitItem())
            library.say("a.ogg", "hello")
            assertEquals(listOf("a.ogg"), awaitItem())
            transcripts.editTurn("a.ogg", 0, "hello", "goodbye")
            assertEquals(listOf("a.ogg"), awaitItem())
            transcripts.relabel("a.ogg", mapOf(Speaker.ME to Speaker.OTHER))
            assertEquals(listOf("a.ogg"), awaitItem())
            library.say("b.ogg", " ")
            assertEquals("nothing was said", listOf("a.ogg"), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun `thousands of calls`() = runTest {
        repeat(3_000) { add("r$it", "Person $it", "052${1_000_000 + it}", startedAt = it.toLong()) }
        repeat(500) { library.say("r$it", "talking about the bank ".repeat(40)) }
        val started = System.nanoTime()
        assertEquals(500, recordings.library("bank").first().count { it.snippet != null })
        assertEquals(3_000, find("").size)
        assertEquals(3_000, recordings.parties().first().size)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000)
    }
}
