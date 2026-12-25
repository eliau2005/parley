package app.parley.speech

import app.parley.core.Engine
import app.parley.core.Speaker
import app.parley.speech.audio.AudioDecoder
import app.parley.speech.audio.CallPcm
import app.parley.speech.gemini.AudioFile
import app.parley.speech.gemini.GeminiCatalogue
import app.parley.speech.gemini.GeminiEngine
import app.parley.speech.gemini.GeminiException
import app.parley.speech.gemini.GeminiKeyStore
import app.parley.speech.gemini.GeminiQuota
import app.parley.speech.gemini.SecretBox
import app.parley.speech.recognition.SpeechRecognizer
import app.parley.speech.recognition.StretchRecognizer
import app.parley.speech.recognition.Token
import app.parley.speech.voice.CallVoices
import app.parley.speech.voice.VoiceBook
import app.parley.speech.voice.VoiceEmbedder
import app.parley.speech.voice.dot
import app.parley.speech.work.CallTranscriber
import app.parley.speech.work.GeminiConsent
import app.parley.speech.work.NoRoom
import app.parley.speech.work.Transcribed
import app.parley.speech.work.UnreachableAudio
import app.parley.speech.work.UnreadableAudio
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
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
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.io.IOException
import kotlin.math.abs

/** The whole path from decoded audio to named turns, with made-up models. */
@RunWith(RobolectricTestRunner::class)
class CallTranscriberTest {
    @get:Rule val folder = TemporaryFolder()
    private val db by lazy { SpeechDb(RuntimeEnvironment.getApplication(), File(folder.root, "speech.db")) }
    private val voices by lazy { VoiceBook(db, FakeLibrary(recording("call"), recording("earlier", number = null))) }
    private val server = MockWebServer()
    private val audio = FakeAudio()

    @Before fun start() = server.start()
    @After fun stop() { server.close(); db.close() }

    private val me = floatArrayOf(1f, 0f, 0f)
    private val them = floatArrayOf(0f, 1f, 0f)

    /** In a mix the user is the 300 Hz tone and the other party the 1100 Hz one; crossings of zero tell them apart. */
    private val embedder = VoiceEmbedder { samples ->
        var crossings = 0
        for (i in 1 until samples.size) if ((samples[i] >= 0) != (samples[i - 1] >= 0)) crossings++
        val hz = crossings * 8000f / samples.size
        val share = ((hz - 300) / 800).coerceIn(0f, 1f)
        floatArrayOf(1 - share, share, 0f)
    }

    /** Hears a word in every second that has sound, named after the second. */
    private val recognizer = object : SpeechRecognizer {
        override fun open() = object : SpeechRecognizer.Session {
            private val heard = mutableListOf<Float>()
            override fun accept(samples: FloatArray) { samples.forEach(heard::add) }
            override fun finish() = heard.chunked(16_000).mapIndexedNotNull { s, second ->
                Token("\u2581w$s", s + .5f).takeIf { second.count { abs(it) > .02f } > 8000 }
            }
            override fun close() = Unit
        }
    }

    /** Hears English in the 1100 Hz tone and nothing in the other. */
    private val english = StretchRecognizer { samples ->
        val other = embedder.embed(samples.copyOfRange(8_000, 32_000))[1] > .5f
        if (other) "so what do you think of that".split(' ').mapIndexed { i, w -> Token(" $w", i * .5f + .3f) } else emptyList()
    }

    private fun decoder(left: FloatArray, right: FloatArray) = AudioDecoder { _, file, _, _ ->
        CallPcm.Writer(file, 16_000, 2).apply { write(listOf(left, right), left.size) }.finish()
    }

    private fun speech(hz: Double, vararg seconds: IntRange) = FloatArray(30 * 16_000).also { out ->
        val tone = tone(hz, 16_000, 30.0, .2)
        for (range in seconds) for (i in range.first * 16_000 until (range.last + 1) * 16_000) out[i] = tone[i]
    }

    private val mine = speech(300.0, 0..5, 12..17, 24..28)
    private val theirs = speech(1100.0, 6..11, 18..23)
    private val mixed = FloatArray(mine.size) { mine[it] + theirs[it] }

    private fun transcribe(
        decoder: AudioDecoder, vararg engine: Engine, ready: Boolean = true, voiceRecognition: Boolean = true,
        allowed: Boolean = true, driveAllowed: Boolean = true, elsePhone: Boolean = false, space: Long = Long.MAX_VALUE,
        languages: Set<String> = setOf("he"),
    ): Transcribed = runBlocking {
        val key = GeminiKeyStore(File(folder.root, "key"), object : SecretBox {
            override fun seal(plain: ByteArray) = plain
            override fun open(sealed: ByteArray) = sealed
        }).apply { save("k") }
        val gemini = GeminiEngine(OkHttpClient(), GeminiQuota(File(folder.root, "quota")), GeminiCatalogue(File(folder.root, "models")), server.url("/").toString().trimEnd('/'), 1)
        CallTranscriber(
            audio, decoder, FakeEngines(ready, recognizer, embedder, english), gemini, key, voices, File(folder.root, "pcm"), { space },
        ) { AudioFile(3, "audio/ogg") { ByteArray(3).inputStream() } }
            .transcribe(recording("call"), engine.toList(), languages, voiceRecognition, MemoryScratch(), GeminiConsent(elsePhone) { drive -> allowed && (!drive || driveAllowed) }) { _, _ -> }
    }

    private fun Transcribed.speakers() = transcript.turns.map { it.speaker }

    @Test fun aCallInTwoLanguagesTakesEachStretchFromTheModelThatKnowsIt() {
        val said = transcribe(decoder(mine, theirs), Engine.ON_DEVICE, languages = setOf("he", "en")).transcript
        assertEquals("parakeet-tdt-110m-en + zipformer2-66m-streaming-he", said.model)
        assertTrue(said.turns.filter { it.speaker == Speaker.OTHER }.all { it.text == "so what do you think of that" })
        assertEquals("w0 w1 w2 w3 w4 w5", said.turns.first { it.speaker == Speaker.ME }.text)
        val mix = transcribe(decoder(mixed, mixed), Engine.ON_DEVICE, languages = setOf("he", "en")).transcript
        assertTrue(mix.turns.any { "so what do you think" in it.text } && mix.turns.any { "w2 w3" in it.text })
    }

    @Test fun oneLanguageNeedsNoOtherModel() {
        val said = transcribe(decoder(mine, theirs), Engine.ON_DEVICE, languages = setOf("en")).transcript
        assertEquals("parakeet-tdt-110m-en", said.model)
        assertTrue(said.turns.isNotEmpty() && said.turns.all { it.speaker == Speaker.OTHER && it.text == "so what do you think of that" })
        assertEquals("zipformer2-66m-streaming-he", transcribe(decoder(mine, theirs), Engine.ON_DEVICE).transcript.model)
    }

    @Test fun separateChannelsAreNamedAndTeachBothVoices() {
        val done = transcribe(decoder(mine, theirs), Engine.ON_DEVICE)
        assertEquals(listOf(Speaker.ME, Speaker.OTHER, Speaker.ME, Speaker.OTHER, Speaker.ME), done.speakers())
        assertEquals("w0 w1 w2 w3 w4 w5", done.transcript.turns[0].text)
        val learned = done.voices!!
        assertTrue(learned.separate && learned.learned)
        assertTrue(learned.first!! dot me > .9f)
        assertTrue(learned.second!! dot them > .9f)
        assertTrue(audio.open.isEmpty())
        assertTrue(File(folder.root, "pcm").listFiles()!!.isEmpty())
    }

    @Test fun mixWithoutAKnownOwnerIsSplitButUnnamed() {
        val done = transcribe(decoder(mixed, mixed), Engine.ON_DEVICE)
        assertEquals(5, done.transcript.turns.size)
        assertEquals(listOf(Speaker.VOICE_1, Speaker.VOICE_2, Speaker.VOICE_1, Speaker.VOICE_2, Speaker.VOICE_1), done.speakers())
        val kept = done.voices!!
        assertTrue(!kept.named && !kept.learned)
        // In the order in which they speak, whichever the separation found first.
        assertTrue(kept.first!! dot me > .9f)
        assertTrue(kept.second!! dot them > .9f)
    }

    @Test fun mixWithAKnownOwnerIsNamed() {
        voices.save(CallVoices("earlier", separate = true, me, null, named = true, learned = true))
        val done = transcribe(decoder(mixed, mixed), Engine.ON_DEVICE)
        assertEquals(listOf(Speaker.ME, Speaker.OTHER, Speaker.ME, Speaker.OTHER, Speaker.ME), done.speakers())
        assertTrue(done.voices!!.learned)
        assertTrue(done.voices.named)
    }

    @Test fun correctionByTheUserOutlivesTranscribingAgain() {
        for (decoder in listOf(decoder(mine, theirs), decoder(mixed, mixed))) {
            voices.forgetAll()
            // Somebody else once spoke into the user's phone, and so the sides come out wrong.
            voices.save(CallVoices("earlier", separate = true, them, null, named = true, learned = true))
            val wrong = transcribe(decoder, Engine.ON_DEVICE)
            voices.save(wrong.voices!!)
            voices.swap("call")
            val again = transcribe(decoder, Engine.ON_DEVICE)
            assertTrue(again.speakers().first() != wrong.speakers().first())
            assertTrue(again.voices!!.confirmed)
            assertTrue(again.voices.first!! dot wrong.voices.second!! > .9f)
        }
    }

    @Test fun aCallWithOneVoiceIsNotToldApart() {
        val done = transcribe(decoder(theirs, theirs), Engine.ON_DEVICE)
        assertTrue(done.speakers().all { it == Speaker.UNKNOWN })
        assertNull(done.voices)
        voices.save(CallVoices("earlier", separate = true, me, null, named = true, learned = true))
        val named = transcribe(decoder(theirs, theirs), Engine.ON_DEVICE)
        assertTrue(named.speakers().all { it == Speaker.OTHER })
        assertTrue(!named.voices!!.learned)
    }

    @Test fun oneConfirmedVoiceIsUsedAlone() {
        voices.save(CallVoices("call", separate = false, null, them, named = true, learned = true, confirmed = true))
        val done = transcribe(decoder(mixed, mixed), Engine.ON_DEVICE)
        assertEquals(Speaker.ME, done.speakers().first())
        assertTrue(done.voices!!.confirmed && done.voices.first!! dot me > .9f)
    }

    @Test fun nothingIsConfirmedThatWasNotUsed() {
        voices.save(CallVoices("call", separate = false, me, them, named = true, learned = true, confirmed = true))
        geminiSays("""[{"start":0,"speaker":"voice 1","text":"א"},{"start":6,"speaker":"voice 2","text":"ב"}]""")
        assertNull(transcribe(decoder(mixed, mixed), Engine.GEMINI, ready = false).voices)
    }

    @Test fun nothingIsKeptWithVoiceRecognitionOff() {
        assertNull(transcribe(decoder(mixed, mixed), Engine.ON_DEVICE, voiceRecognition = false).voices)
        val separate = transcribe(decoder(mine, theirs), Engine.ON_DEVICE, voiceRecognition = false)
        assertNull(separate.voices)
        assertEquals(Speaker.ME, separate.speakers().first())
    }

    @Test fun silenceIsAnEmptyTranscript() {
        val silence = FloatArray(30 * 16_000)
        assertTrue(transcribe(decoder(silence, silence), Engine.ON_DEVICE).transcript.turns.isEmpty())
    }

    private fun geminiSays(json: String) = server.enqueue(
        MockResponse.Builder().body("""data: {"candidates":[{"content":{"parts":[{"text":${JsonPrimitive(json)}}]},"finishReason":"STOP"}]}""").build(),
    )

    @Test fun geminisTurnsAreNamedByOurOwnEars() {
        geminiSays("""[{"start":0,"speaker":"other","text":"אחת שתיים שלוש"},{"start":6.2,"speaker":"me","text":"ארבע חמש שש"}]""")
        val done = transcribe(decoder(mine, theirs), Engine.GEMINI)
        assertEquals(Engine.GEMINI, done.transcript.engine)
        assertEquals("gemini-3.8-flash", done.transcript.model)
        assertEquals(listOf(Speaker.ME, Speaker.OTHER), done.speakers())
        assertNotNull(done.voices)
    }

    @Test fun geminiWorksWithoutTheModelsOnThePhone() {
        geminiSays("""[{"start":0,"speaker":"voice 1","text":"א"},{"start":6,"speaker":"voice 2","text":"ב"}]""")
        val done = transcribe(decoder(mixed, mixed), Engine.GEMINI, ready = false)
        assertEquals(listOf(Speaker.VOICE_1, Speaker.VOICE_2), done.speakers())
        assertNull(done.voices)
    }

    @Test fun phoneStepsInWhenGeminiFails() {
        repeat(3) { server.enqueue(MockResponse.Builder().code(429).build()) }
        val done = transcribe(decoder(mine, theirs), Engine.GEMINI, Engine.ON_DEVICE)
        assertEquals(Engine.ON_DEVICE, done.transcript.engine)
        assertEquals(GeminiException.Kind.DAY_QUOTA, done.geminiFailure!!.kind)
        assertThrows(GeminiException::class.java) { transcribe(decoder(mine, theirs), Engine.GEMINI) }
        assertTrue(audio.open.isEmpty())
    }

    @Test fun emptyAndMalformedAnswersLetThePhoneStepIn() {
        geminiSays("[]")
        repeat(2) { server.enqueue(MockResponse.Builder().body("data: {\"candidates\":[7]}").build()) }
        assertEquals(Engine.ON_DEVICE, transcribe(decoder(mine, theirs), Engine.GEMINI, Engine.ON_DEVICE).transcript.engine)
    }

    @Test fun nothingIsSentOnceGeminiIsOff() {
        val done = transcribe(decoder(mine, theirs), Engine.GEMINI, Engine.ON_DEVICE, allowed = false)
        assertEquals(Engine.ON_DEVICE, done.transcript.engine)
        assertEquals(0, server.requestCount)
    }

    @Test fun audioFromDriveIsNotSentWithoutConsent() {
        // The library still has it on the phone, but it had to be downloaded.
        audio.scheme = "file"
        val done = transcribe(decoder(mine, theirs), Engine.GEMINI, Engine.ON_DEVICE, driveAllowed = false)
        assertEquals(Engine.ON_DEVICE, done.transcript.engine)
        val again = transcribe(decoder(mine, theirs), Engine.GEMINI, driveAllowed = false, elsePhone = true)
        assertEquals(Engine.ON_DEVICE, again.transcript.engine)
        assertNull(again.geminiFailure)
        assertEquals(
            GeminiException.Kind.NOT_ALLOWED,
            assertThrows(GeminiException::class.java) { transcribe(decoder(mine, theirs), Engine.GEMINI, driveAllowed = false) }.kind,
        )
        assertEquals(0, server.requestCount)

        geminiSays("""[{"start":0,"speaker":"me","text":"א"}]""")
        assertEquals(Engine.GEMINI, transcribe(decoder(mine, theirs), Engine.GEMINI).transcript.engine)
        audio.scheme = "content"
        geminiSays("""[{"start":0,"speaker":"me","text":"א"}]""")
        assertEquals(Engine.GEMINI, transcribe(decoder(mine, theirs), Engine.GEMINI, driveAllowed = false).transcript.engine)
    }

    @Test fun outsideTroubleIsToldFromABadRecording() {
        assertThrows(NoRoom::class.java) { transcribe(decoder(mine, theirs), Engine.ON_DEVICE, space = 1000) }
        audio.failure = IOException("private")
        assertThrows(UnreachableAudio::class.java) { transcribe(decoder(mine, theirs), Engine.ON_DEVICE) }
    }

    @Test fun failedDecodingReleasesTheAudio() {
        assertThrows(UnreadableAudio::class.java) { transcribe({ _, _, _, _ -> throw IOException() }, Engine.ON_DEVICE) }
        assertTrue(audio.open.isEmpty())
    }
}
