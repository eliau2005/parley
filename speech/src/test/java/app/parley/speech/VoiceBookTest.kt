package app.parley.speech

import app.parley.core.Speaker
import app.parley.core.VoiceprintInfo
import app.parley.speech.voice.CallVoices
import app.parley.speech.voice.VoiceBook
import app.parley.speech.voice.blend
import app.parley.speech.voice.dot
import app.parley.speech.work.VoiceNamer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

@RunWith(RobolectricTestRunner::class)
class VoiceBookTest {
    @get:Rule val folder = TemporaryFolder()
    private val db by lazy { SpeechDb(RuntimeEnvironment.getApplication(), File(folder.root, "speech.db")) }
    private val book by lazy { VoiceBook(db, library) }
    private val library = FakeLibrary(
        recording("a"), recording("b", number = "051"), recording("c"), recording("d"), recording("old", number = "077"),
    )
    private val r = Noise(5)
    private val me = r.vector()
    private val them = r.vector()

    @After fun close() = db.close()

    private fun near(v: FloatArray) = v.blend(r.vector(), .3f)
    private fun separate(id: String, mine: FloatArray? = near(me), other: FloatArray? = near(them)) =
        CallVoices(id, separate = true, mine, other, named = true, learned = true)

    @Test fun learnsOwnerAndContacts() = runBlocking {
        assertNull(book.owner())
        assertEquals(VoiceprintInfo(false, 0, 0), book.info.first())
        book.save(separate("a"))
        book.save(separate("b"))
        assertTrue(book.owner()!! dot me > .9f)
        assertTrue(book.contact("050")!! dot them > .9f)
        assertNull(book.contact("052"))
        assertNull(book.contact(null))
        assertEquals(VoiceprintInfo(true, 2, 2), book.info.first())
    }

    @Test fun transcribingAgainDoesNotCountTwice() = runBlocking {
        book.save(separate("a"))
        book.save(separate("a"))
        assertEquals(1, book.info.first().ownerSamples)
    }

    @Test fun strangerOnTheOwnersSideIsOutvoted() {
        listOf("a", "b", "c").forEach { book.save(separate(it)) }
        val before = book.owner()!!
        book.save(separate("d", mine = r.vector()))
        assertArrayEquals(before, book.owner()!!, 1e-6f)
    }

    @Test fun swapCorrectsWhatWasLearnedAndSwapsBack(): Unit = runBlocking {
        book.save(separate("a", mine = near(them), other = near(me)))
        book.swap("a")
        assertTrue(book.owner()!! dot me > .9f)
        assertTrue(book.contact("050")!! dot them > .9f)
        assertTrue(book.get("a")!!.confirmed)
        book.swap("a")
        assertTrue(book.owner()!! dot them > .9f)
        assertEquals(false, book.get("a")!!.confirmed)
        book.swap("b")
        assertTrue(book.get("b")!!.run { confirmed && swapped && first == null })
    }

    @Test fun callsTooUnclearToLearnFromAreLearnedOnceCorrected(): Unit = runBlocking {
        book.save(CallVoices("a", separate = false, them, me, named = true, learned = false))
        assertNull(book.contact("050"))
        book.swap("a")
        assertArrayEquals(them, book.contact("050")!!, 1e-6f)
        book.swap("a")
        assertNull(book.contact("050"))
        assertEquals(false, book.get("a")!!.learned)
    }

    @Test fun forgetAllLeavesNothing() = runBlocking {
        book.save(separate("a"))
        book.forgetAll()
        assertNull(book.owner())
        assertNull(book.get("a"))
        assertEquals(VoiceprintInfo(false, 0, 0), book.info.first())
    }

    @Test fun voicesFollowTheContactOfTheirCall() = runBlocking {
        book.save(separate("a"))
        library.rows.value += "a" to recording("a", number = "099")
        assertNull(book.contact("050"))
        assertTrue(book.contact("099")!! dot them > .9f)
    }

    private fun unnamed(id: String) = CallVoices(id, separate = false, near(them), near(me), named = false, learned = false)

    @Test fun unnamedCallsGetTheirNamesOnceTheOwnerIsKnown() = runBlocking {
        val transcripts = library.asTranscripts
        transcripts.save(transcript("old", Speaker.VOICE_1, Speaker.VOICE_2, Speaker.VOICE_1))
        book.save(unnamed("old"))
        val namer = VoiceNamer(book, transcripts)

        namer.nameWhatIsKnown()
        assertEquals(Speaker.VOICE_1, transcripts.get("old")!!.turns[0].speaker)
        assertNull(book.contact("077"))

        book.save(separate("a"))
        namer.nameWhatIsKnown()
        assertEquals(listOf(Speaker.OTHER, Speaker.ME, Speaker.OTHER), transcripts.get("old")!!.turns.map { it.speaker })
        assertNotNull(book.contact("077"))
        assertTrue(book.unnamed().isEmpty())
    }

    @Test fun theUserCanTeachTheirVoiceFromARegularCall() = runBlocking {
        book.save(unnamed("old"))
        book.swap("old")
        assertNull(book.owner())
        book.identify("old", firstIsMe = false)
        assertTrue(book.owner()!! dot me > .9f)
        assertTrue(book.contact("077")!! dot them > .9f)
        // Said to be the wrong way round after all, and then not.
        book.swap("old")
        assertTrue(book.owner()!! dot them > .9f)
        book.swap("old")
        assertTrue(book.owner()!! dot me > .9f)
        assertTrue(book.get("old")!!.confirmed)
    }
}
