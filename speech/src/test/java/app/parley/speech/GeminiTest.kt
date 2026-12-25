package app.parley.speech

import app.parley.core.GeminiKeyCheck
import app.parley.core.GeminiModel
import app.parley.core.GeminiModels
import app.parley.speech.audio.Layout
import app.parley.speech.gemini.AudioFile
import app.parley.speech.gemini.GeminiAnswer
import app.parley.speech.gemini.GeminiCatalogue
import app.parley.speech.gemini.GeminiEngine
import app.parley.speech.gemini.GeminiException
import app.parley.speech.gemini.GeminiKeyStore
import app.parley.speech.gemini.GeminiQuota
import app.parley.speech.gemini.GeminiTurn
import app.parley.speech.gemini.SecretBox
import app.parley.speech.gemini.isOtherModel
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
    private fun catalogue() = GeminiCatalogue(File(folder.root, "models.json")) { now }
    private fun engine() = GeminiEngine(OkHttpClient(), quota(), catalogue(), server.url("/").toString().trimEnd('/'), overloadWaitMs = 1)
    private fun file(size: Long = audio.size.toLong()) = AudioFile(size, "audio/ogg") { audio.inputStream() }
    private fun ask(file: AudioFile = file(), chosen: String? = null) =
        runBlocking { engine().transcribe({ "secret" }, file, Layout.MIX, 60_000, chosen) {} }
    private fun failure(chosen: String?) = assertThrows(GeminiException::class.java) { ask(chosen = chosen) }.kind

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
        repeat(2) { refuse(429) }
        assertEquals(GeminiException.Kind.DAY_QUOTA, assertThrows(GeminiException::class.java) { ask() }.kind)
        assertEquals(GeminiException.Kind.DAY_QUOTA, assertThrows(GeminiException::class.java) { ask() }.kind)
        assertEquals(2, server.requestCount)
    }

    @Test fun whatIsStoredAboutAModelNoLongerAskedCountsForNothing() {
        quota().usedUpToday("gemini-3.5-flash")
        assertNull(engine().blockedUntil(null))
        quota().usedUpToday("gemini-3.8-flash")
        quota().usedUpThisMinute("gemini-3.6-flash")
        now = now.plusSeconds(30)
        assertEquals("not held open by the one that is gone", now.plusSeconds(30), engine().blockedUntil(null))
    }

    @Test fun busyModelsAreTriedOnceMore() {
        refuse(503)
        answer(event("", "SAFETY"))
        good()
        assertEquals("gemini-3.8-flash", ask().model)
        assertEquals(3, server.requestCount)
    }

    @Test fun emptyAndMalformedAnswersPassToTheNextModelOnce() {
        answer(event("[]", "STOP"))
        answer("""data: {"candidates":[7]}""")
        assertEquals(GeminiException.Kind.NO_ANSWER, failure(null))
        answer("data: nonsense")
        answer("")
        assertEquals(GeminiException.Kind.NO_ANSWER, failure(null))
        assertEquals(4, server.requestCount)
    }

    @Test fun aMinutesQuotaIsNotADays() {
        repeat(2) { refuse(429, """{"quotaId":"GenerateRequestsPerMinutePerProjectPerModel"}""") }
        assertEquals(GeminiException.Kind.MINUTE_QUOTA, assertThrows(GeminiException::class.java) { ask() }.kind)
        assertEquals(now.plusSeconds(60), engine().blockedUntil(null))
        now = now.plusSeconds(61)
        assertNull(engine().blockedUntil(null))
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

    @Test fun aChosenModelIsTheOnlyOneAsked() {
        good()
        assertEquals(CHOSEN, ask(chosen = CHOSEN).model)
        refuse(429, """{"quotaId":"GenerateRequestsPerDayPerProjectPerModel"}""")
        assertEquals(GeminiException.Kind.DAY_QUOTA, failure(CHOSEN))
        assertEquals("nothing is sent before the quota renews", GeminiException.Kind.DAY_QUOTA, failure(CHOSEN))
        assertEquals(Instant.parse("2026-01-11T08:00:00Z"), engine().blockedUntil(CHOSEN))
        assertNull("the others are not affected", engine().blockedUntil(null))
        now = Instant.parse("2026-01-11T08:00:00Z")
        refuse(503); refuse(503)
        assertEquals(GeminiException.Kind.BUSY, failure(CHOSEN))
        answer(event("", "SAFETY"))
        assertEquals(GeminiException.Kind.NO_ANSWER, failure(CHOSEN))
        assertFalse(engine().isRefused(CHOSEN))
        assertEquals(List(5) { CHOSEN }, models())
    }

    @Test fun aRefusedChoiceIsNotAskedAgainUntilChosenAnew() {
        val refusals = listOf(
            404 to "", 402 to "", 429 to "Quota exceeded for metric: x, limit: 0, model: y", 400 to """{"status":"FAILED_PRECONDITION"}""",
            400 to "Audio input modality is not enabled for models/y",
        )
        for ((code, body) in refusals) {
            val before = server.requestCount
            refuse(code, body)
            assertEquals("$code $body", GeminiException.Kind.MODEL_REFUSED, failure(CHOSEN))
            // Also by the next process.
            assertEquals(GeminiException.Kind.MODEL_REFUSED, failure(CHOSEN))
            assertEquals(before + 1, server.requestCount)
            catalogue().forgetRefusals()
            assertFalse(engine().isRefused(CHOSEN))
        }
        refuse(400, "The audio is broken")
        assertEquals("this may be about the call", GeminiException.Kind.NO_ANSWER, failure(CHOSEN))
        refuse(429, "Quota exceeded for metric: x, limit: 20, model: y")
        assertEquals(GeminiException.Kind.DAY_QUOTA, failure(CHOSEN))
    }

    @Test fun automaticGoesOnPastARefusingModel() {
        refuse(404); good()
        assertEquals("gemini-3.6-flash", ask().model)
        refuse(429, "limit: 0"); good()
        assertEquals("gemini-3.6-flash", ask().model)
        assertTrue(catalogue().models.value.refused.isEmpty())
        assertFalse(quota().available("gemini-3.8-flash"))
    }

    @Test fun aFailedUploadSaysNothingAboutTheModel() {
        refuse(404)
        val large = ByteArray(15 * 1024 * 1024)
        assertThrows(GeminiException::class.java) { ask(AudioFile(large.size.toLong(), "audio/ogg") { large.inputStream() }, CHOSEN) }
        assertFalse(engine().isRefused(CHOSEN))
    }

    @Test fun anotherModelInPlaceOfTheChosenOneIsNoticed() {
        val turns = event("""[{"start":1,"speaker":"a","text":"x"}]""", "STOP").dropLast(1)
        answer("$turns,\"modelVersion\":\"$CHOSEN-001\"}")
        assertEquals(CHOSEN, ask(chosen = CHOSEN).model)
        assertFalse(engine().isRefused(CHOSEN))
        answer("$turns,\"modelVersion\":\"gemini-9-ultra\"}")
        assertEquals("the transcript says who made it", "gemini-9-ultra", ask(chosen = CHOSEN).model)
        assertEquals(GeminiException.Kind.MODEL_REFUSED, failure(CHOSEN))
        assertEquals(2, server.requestCount)
        // Cut off by an overload, it is not asked a second time.
        catalogue().forgetRefusals()
        answer("$turns,\"modelVersion\":\"gemini-9-ultra\"}", """data: {"error":{"code":503}}""")
        assertEquals(GeminiException.Kind.MODEL_REFUSED, failure(CHOSEN))
        assertEquals(3, server.requestCount)
        // Automatic goes on using its models, but the transcript says who made it there too.
        answer("$turns,\"modelVersion\":\"gemini-9-ultra\"}")
        assertEquals("gemini-9-ultra", ask().model)
        answer("$turns,\"modelVersion\":\"gemini-3.8-flash-001\"}")
        assertEquals("gemini-3.8-flash", ask().model)
        assertTrue(catalogue().models.value.refused.all { it == CHOSEN })
    }

    @Test fun versionsOfAModelAreThatModel() {
        for (version in listOf("gemini-9-pro", "models/gemini-9-pro", "gemini-9-pro-001", "gemini-9-pro-preview-09-2026", "gemini-9-pro-11-2026")) {
            assertFalse(version, isOtherModel("gemini-9-pro", version))
        }
        assertFalse(isOtherModel("gemini-9-pro-preview", "gemini-9-pro"))
        assertTrue(isOtherModel("gemini-9-flash", "gemini-9-flash-lite"))
        assertTrue(isOtherModel("gemini-9-flash", "gemini-10-flash"))
    }

    private fun entry(id: String, methods: String = "generateContent", room: Int = 65536) =
        """{"name":"models/$id","displayName":"Name of $id","outputTokenLimit":$room,"supportedGenerationMethods":["$methods"]}"""

    @Test fun onlyModelsThatCanTranscribeAreListed() = runBlocking {
        val unfit = listOf(
            "gemini-transcribe-1", "gemini-3.5-transcribe", "gemini-3.8-flash-tts", "gemini-3.1-flash-image", "gemini-4-live", "gemini-embedding-2",
            "gemini-flash-latest", "gemini-omni-1.2-flash", "gemini-nano-banana-3", "gemini-2.5-flash", "gemini-3-flash-preview", "gemma-4", "lyria-4",
        )
        val first = unfit.map { entry(it) } + entry("gemini-3.8-flash") + entry("gemini-4-neon", "embedContent") + entry("gemini-3-tiny", room = 8192)
        answer("""{"models":[${first.joinToString()}],"nextPageToken":"a b"}""")
        answer("""{"models":[${entry("gemini-4-carbon", room = 1_048_576)},{"name":"models/gemini-9","supportedGenerationMethods":["generateContent"]}]}""")
        val listed = engine().models("secret")
        assertEquals(listOf("gemini-3.8-flash", "gemini-4-carbon", "gemini-9"), listed.map { it.id })
        assertEquals(listOf("Name of gemini-3.8-flash", "Name of gemini-4-carbon", "gemini-9"), listed.map { it.name })
        assertEquals("secret", server.takeRequest().headers["x-goog-api-key"])
        val second = server.takeRequest()
        assertEquals("a b", second.url.queryParameter("pageToken"))
        assertFalse("secret" in second.url.toString())
    }

    @Test fun theListOutlivesTheProcessAndAgesAfterADay() {
        val listed = listOf(GeminiModel(CHOSEN, "Nine"))
        assertFalse(catalogue().isFresh())
        catalogue().save(listed)
        catalogue().refuse(CHOSEN)
        assertEquals(GeminiModels(listed, setOf(CHOSEN)), catalogue().models.value)
        assertTrue(catalogue().isFresh())
        now = now.plusSeconds(86_400)
        assertFalse(catalogue().isFresh())
        assertEquals("still there when offline", listed, catalogue().models.value.listed)
        File(folder.root, "models.json").writeText("{")
        assertEquals(GeminiModels(), catalogue().models.value)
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

    private companion object { const val CHOSEN = "gemini-9-pro" }
}
