package app.parley.speech

import app.parley.core.GeminiKeyCheck
import app.parley.speech.audio.Layout
import app.parley.speech.gemini.AudioFile
import app.parley.speech.gemini.GeminiAnswer
import app.parley.speech.gemini.GeminiEngine
import app.parley.speech.gemini.GeminiException
import app.parley.speech.gemini.GeminiKeyStore
import app.parley.speech.gemini.GeminiQuota
import app.parley.speech.gemini.GeminiTurn
import app.parley.speech.gemini.SecretBox
import app.parley.speech.gemini.nameTurns
import app.parley.speech.voice.VoiceTrack
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.KeyStoreException
import java.security.ProviderException
import java.time.Instant
import java.util.Base64
import javax.crypto.AEADBadTagException

class GeminiTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = MockWebServer()
    private var now = Instant.parse("2026-01-10T20:00:00Z")
    private val audio = ByteArray(10_001) { it.toByte() }

    @Before fun start() = server.start()
    @After fun stop() = server.close()

    private fun quota() = GeminiQuota(File(folder.root, "quota.json")) { now }
    private fun engine() = GeminiEngine(OkHttpClient(), quota(), server.url("/").toString().trimEnd('/'), overloadWaitMs = 1)
    private fun file(size: Long = audio.size.toLong()) = AudioFile(size, "audio/ogg") { audio.inputStream() }
    private fun ask(file: AudioFile = file()) = runBlocking { engine().transcribe({ "secret" }, file, Layout.MIX, 60_000) {} }

    private fun event(text: String, finish: String? = null) =
        """data: {"candidates":[{"content":{"parts":[{"text":${JsonPrimitive(text)}}]}${finish?.let { ""","finishReason":"$it"""" }.orEmpty()}}]}"""

    private fun answer(vararg events: String) = server.enqueue(MockResponse.Builder().body(events.joinToString("\r\n\r\n")).build())
    private fun refuse(code: Int, body: String = "") = server.enqueue(MockResponse.Builder().code(code).body(body).build())
    private fun good() = answer(event("""[{"start": 1.5, "speaker": "voice 1", "te"""), event("""xt": "שלום"}]""", "STOP"))

    private fun models(): List<String> = List(server.requestCount) { server.takeRequest().url.encodedPath.substringAfterLast('/').substringBefore(':') }

    @Test fun answerIsPutTogetherFromTheStream() {
        good()
        val result = ask()
        assertEquals("gemini-3.8-flash", result.model)
        assertEquals(listOf(GeminiTurn(1.5f, "voice 1", "שלום")), result.turns)
    }

    @Test fun requestCarriesTheWholeAudioAndNoKeyInTheAddress() {
        good()
        ask()
        val request = server.takeRequest()
        assertEquals("secret", request.headers["x-goog-api-key"])
        assertFalse("secret" in request.url.toString())
        val body = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
        val parts = body.getValue("contents").jsonArray[0].jsonObject.getValue("parts").jsonArray
        val data = parts[1].jsonObject.getValue("inline_data").jsonObject.getValue("data").jsonPrimitive.content
        assertArrayEquals(audio, Base64.getDecoder().decode(data))
        assertEquals(request.headers["Content-Length"]!!.toLong(), request.body!!.size.toLong())
        assertEquals(4, body.getValue("safetySettings").jsonArray.size)
        assertEquals("65536", body.getValue("generationConfig").jsonObject.getValue("maxOutputTokens").jsonPrimitive.content)
    }

    @Test fun largeFilesAreUploadedFirst() {
        server.enqueue(MockResponse.Builder().addHeader("X-Goog-Upload-URL", server.url("/put").toString()).build())
        server.enqueue(MockResponse.Builder().body("""{"file":{"name":"files/a","uri":"https://files/a","state":"ACTIVE"}}""").build())
        good()
        val large = ByteArray(15 * 1024 * 1024)
        ask(AudioFile(large.size.toLong(), "audio/ogg") { large.inputStream() })
        assertEquals("/upload/v1beta/files", server.takeRequest().url.encodedPath)
        assertEquals(large.size.toLong(), server.takeRequest().bodySize)
        assertTrue("\"file_uri\":\"https://files/a\"" in server.takeRequest().body!!.utf8())
    }

    @Test fun modelOverItsDailyQuotaIsSkippedUntilMidnightPacific() {
        refuse(429, """{"error":{"details":[{"quotaId":"GenerateRequestsPerDayPerProjectPerModel-FreeTier"}]}}"""); good()
        assertEquals("gemini-3.6-flash", ask().model)
        good()
        assertEquals("gemini-3.6-flash", ask().model)
        now = Instant.parse("2026-01-11T07:59:00Z")
        assertFalse(quota().available("gemini-3.8-flash"))
        now = Instant.parse("2026-01-11T08:00:00Z")
        good()
        assertEquals("gemini-3.8-flash", ask().model)
        assertEquals(listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.6-flash", "gemini-3.8-flash"), models())
    }

    @Test fun minuteQuotaPassesAfterAMinute() {
        refuse(429, """{"quotaId":"GenerateRequestsPerMinutePerProjectPerModel"}"""); good()
        ask()
        assertFalse(quota().available("gemini-3.8-flash"))
        now = now.plusSeconds(61)
        assertTrue(quota().available("gemini-3.8-flash"))
    }

    @Test fun everyModelOverItsQuotaIsAQuotaFailure() {
        repeat(3) { refuse(429) }
        assertEquals(GeminiException.Kind.DAY_QUOTA, assertThrows(GeminiException::class.java) { ask() }.kind)
        assertEquals(GeminiException.Kind.DAY_QUOTA, assertThrows(GeminiException::class.java) { ask() }.kind)
        assertEquals(3, server.requestCount)
    }

    @Test fun busyModelsAreTriedOnceMore() {
        refuse(503)
        answer(event("", "SAFETY"))
        answer("")
        good()
        assertEquals("gemini-3.8-flash", ask().model)
        assertEquals(4, server.requestCount)
    }

    @Test fun emptyAndMalformedAnswersPassToTheNextModelOnce() {
        answer(event("[]", "STOP"))
        answer("""data: {"candidates":[7]}""")
        answer("data: nonsense")
        assertEquals(GeminiException.Kind.NO_ANSWER, assertThrows(GeminiException::class.java) { ask() }.kind)
        assertEquals(3, server.requestCount)
    }

    @Test fun aMinutesQuotaIsNotADays() {
        repeat(3) { refuse(429, """{"quotaId":"GenerateRequestsPerMinutePerProjectPerModel"}""") }
        assertEquals(GeminiException.Kind.MINUTE_QUOTA, assertThrows(GeminiException::class.java) { ask() }.kind)
        assertEquals(now.plusSeconds(60), engine().blockedUntil())
        now = now.plusSeconds(61)
        assertNull(engine().blockedUntil())
    }

    @Test fun turningItOffBetweenModelsStopsTheAudio() {
        refuse(503)
        var asked = 0
        val e = assertThrows(GeminiException::class.java) {
            runBlocking { engine().transcribe({ if (asked++ == 0) "k" else null }, file(), Layout.MIX, 60_000) {} }
        }
        assertEquals(GeminiException.Kind.NOT_ALLOWED, e.kind)
        assertEquals(1, server.requestCount)
    }

    @Test fun troubleWithKeystoreIsAFailureOfGeminiAndKeepsTheKey() {
        val e = assertThrows(GeminiException::class.java) {
            runBlocking { engine().transcribe({ throw ProviderException("busy") }, file(), Layout.MIX, 60_000) {} }
        }
        assertEquals(GeminiException.Kind.BUSY, e.kind)
        val store = GeminiKeyStore(File(folder.root, "key"), object : SecretBox {
            override fun seal(plain: ByteArray) = plain
            override fun open(sealed: ByteArray): ByteArray = throw KeyStoreException()
        })
        store.save("secret")
        assertThrows(KeyStoreException::class.java) { store.read() }
        assertTrue(store.isSet.value)
    }

    @Test fun badKeyAndCutAnswersAreNotRepeated() {
        refuse(400, """{"error":{"message":"API key not valid."}}""")
        assertEquals(GeminiException.Kind.BAD_KEY, assertThrows(GeminiException::class.java) { ask() }.kind)
        answer(event("[{", "MAX_TOKENS"))
        assertEquals(GeminiException.Kind.FATAL, assertThrows(GeminiException::class.java) { ask() }.kind)
        assertEquals(2, server.requestCount)
    }

    @Test fun errorInsideTheStreamIsAnError() {
        val answer = GeminiAnswer()
        val e = assertThrows(GeminiException::class.java) { answer.line("""data: {"error":{"code":429,"message":"private text"}}""") }
        assertEquals(GeminiException.Kind.DAY_QUOTA, e.kind)
        assertFalse("private" in e.message!!)
    }

    @Test fun progressFollowsTheStartTimes() {
        val answer = GeminiAnswer()
        assertNull(answer.reached())
        answer.line(event("""[{"start": 3, "speaker":"a","text":"x"},{"start": 41.5,"""))
        assertEquals(41.5f, answer.reached())
    }

    @Test fun oddTurnsAreTolerated() {
        val answer = GeminiAnswer()
        answer.line(event("""[{"start":"7","speaker":"b","text":" y "},{"start":2,"text":"x"},{"start":3,"speaker":"a","text":" "}]"""))
        assertEquals(listOf(GeminiTurn(2f, "", "x"), GeminiTurn(7f, "b", "y")), answer.turns())
    }

    @Test fun keyIsChecked() = runBlocking {
        refuse(200, "{}"); refuse(429); refuse(400); refuse(403); refuse(503)
        val results = List(5) { engine().check("k") }
        assertEquals(
            listOf(GeminiKeyCheck.VALID, GeminiKeyCheck.VALID, GeminiKeyCheck.INVALID, GeminiKeyCheck.INVALID, GeminiKeyCheck.NO_NETWORK), results,
        )
        assertEquals(GeminiKeyCheck.INVALID, engine().check("מפתח"))
        server.close()
        assertEquals(GeminiKeyCheck.NO_NETWORK, engine().check("k"))
    }

    @Test fun keyIsStoredOnlySealed() {
        val file = File(folder.root, "key")
        val box = object : SecretBox {
            override fun seal(plain: ByteArray) = plain.reversedArray()
            override fun open(sealed: ByteArray) =
                if (sealed.size < 3) throw AEADBadTagException() else sealed.reversedArray()
        }
        val store = GeminiKeyStore(file, box)
        assertFalse(store.isSet.value)
        store.save("secret")
        assertEquals("terces", file.readText())
        assertEquals("secret", GeminiKeyStore(file, box).read())
        file.writeText("x")
        assertNull(store.read())
        assertFalse(store.isSet.value)
        assertFalse(file.exists())
    }

    /** The first voice speaks for ten seconds, then the second for ten. */
    private val track = VoiceTrack(FloatArray(50) { it * .4f }, BooleanArray(50) { it < 25 })

    @Test fun ownTrackNamesTheTurns() {
        val turns = listOf(GeminiTurn(0f, "voice 2", "aaaaaaaaaa"), GeminiTurn(4f, "voice 2", "bbbbbbbbbbbbbbbb"), GeminiTurn(11f, "voice 1", "cccccccccccccc"))
        val named = nameTurns(turns, track, 20_000)
        assertEquals(listOf(true, false), named.map { it.first })
        assertEquals("aaaaaaaaaa bbbbbbbbbbbbbbbb", named[0].text)
        assertEquals(11_000L, named[1].startMs)
    }

    @Test fun labelsHelpWhereTheTimesAreTooShortToTell() {
        // The short answer falls just before the change by Gemini's clock, but its label belongs to the second voice.
        val turns = listOf(GeminiTurn(0f, "a", "x".repeat(60)), GeminiTurn(9.2f, "b", "כן"), GeminiTurn(10f, "b", "y".repeat(70)))
        assertEquals(listOf(true, false), nameTurns(turns, track, 20_000).map { it.first })
    }

    @Test fun withoutATrackLabelsStillSeparate() {
        val turns = listOf(GeminiTurn(0f, "a", "x"), GeminiTurn(2f, "b", "y"), GeminiTurn(4f, "a", "z"))
        assertEquals(listOf(true, false, true), nameTurns(turns, VoiceTrack.NONE, 5_000).map { it.first })
    }
}
