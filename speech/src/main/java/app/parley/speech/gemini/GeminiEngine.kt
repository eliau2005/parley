package app.parley.speech.gemini

import app.parley.core.GeminiKeyCheck
import app.parley.core.GeminiModel
import app.parley.speech.audio.Layout
import app.parley.speech.fetch
import app.parley.speech.gemini.GeminiException.Kind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.source
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.GeneralSecurityException
import java.security.ProviderException
import java.time.Instant
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit

/** The recording as it is, read again for every request. */
internal class AudioFile(val size: Long, val mimeType: String, val open: () -> InputStream)

internal class GeminiResult(val model: String, val turns: List<GeminiTurn>)

internal class GeminiEngine(
    client: OkHttpClient,
    private val quota: GeminiQuota,
    private val catalogue: GeminiCatalogue,
    private val baseUrl: String = "https://generativelanguage.googleapis.com",
    /** Overloads usually pass within seconds. */
    private val overloadWaitMs: Long = 15_000,
) {
    /** The read timeout is the longest silence allowed: an overloaded model can hang for minutes. */
    private val client = client.newBuilder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(75, TimeUnit.SECONDS).writeTimeout(75, TimeUnit.SECONDS)
        .build()

    suspend fun check(key: String): GeminiKeyCheck = try {
        client.fetch(Request.Builder().url("$baseUrl/v1beta/models?pageSize=1").header(KEY, key).build()) { response ->
            when {
                // Over its quota is still a working key.
                response.isSuccessful || response.code == 429 -> GeminiKeyCheck.VALID
                response.code >= 500 -> GeminiKeyCheck.NO_NETWORK
                else -> GeminiKeyCheck.INVALID
            }
        }
    } catch (_: IOException) {
        GeminiKeyCheck.NO_NETWORK
    } catch (_: IllegalArgumentException) {
        // Characters that cannot be in a header cannot be in a key.
        GeminiKeyCheck.INVALID
    }

    /** The models that can transcribe calls, of all those Google lists for [key]. Any trouble is thrown. */
    suspend fun models(key: String): List<GeminiModel> {
        val found = mutableListOf<GeminiModel>()
        var next: String? = null
        repeat(MAX_PAGES) {
            val address = "$baseUrl/v1beta/models".toHttpUrl().newBuilder().addQueryParameter("pageSize", "1000")
            next?.let { address.addQueryParameter("pageToken", it) }
            val page = client.fetch(Request.Builder().url(address.build()).header(KEY, key).build()) { it.json() }
            (page["models"] as? JsonArray)?.mapNotNullTo(found) { usableModel(it.jsonObject) }
            next = page["nextPageToken"]?.jsonPrimitive?.contentOrNull?.ifEmpty { null } ?: return found
        }
        return found
    }

    private fun toTry(chosen: String?) = if (chosen == null) MODELS else listOf(chosen)

    /** When there is quota again for the [chosen] model (null: for any of our own), or null when there is some now. */
    fun blockedUntil(chosen: String?): Instant? = quota.blockedUntil(toTry(chosen))

    /** Has Google refused the model that the user chose? */
    fun isRefused(chosen: String?) = chosen != null && chosen in catalogue.models.value.refused

    fun quotaFailure(until: Instant) =
        GeminiException(if (quota.isLong(until)) Kind.DAY_QUOTA else Kind.MINUTE_QUOTA, "Over its quota")

    /**
     * Tries each model that has quota left, and goes round once more if one of them was only busy. [key] is asked for before
     * every request and gives null when the audio may no longer be sent. Fails only with [GeminiException].
     *
     * With a model [chosen] by the user no other is ever tried, because another may cost more. [languages]: codes of those that
     * may be spoken in the call.
     */
    suspend fun transcribe(
        key: suspend () -> String?, audio: AudioFile, layout: Layout, durationMs: Long, chosen: String? = null, languages: Set<String> = emptySet(),
        progress: (Float) -> Unit,
    ): GeminiResult {
        var failure: GeminiException? = null
        var uploaded: String? = null
        val task = prompt(layout, languages)
        for (round in 0..1) {
            // Also seen between the rounds: a model put in its place may have answered in the first.
            if (isRefused(chosen)) throw GeminiException(Kind.MODEL_REFUSED, "Refused before")
            for (model in toTry(chosen)) {
                if (!quota.available(model)) continue
                var answer: GeminiAnswer? = null
                try {
                    if (audio.size > INLINE_LIMIT && uploaded == null) uploaded = upload(allowed(key), audio)
                    val allowed = allowed(key)
                    answer = GeminiAnswer()
                    ask(allowed, model, audio, uploaded, task, durationMs, answer, progress)
                    return GeminiResult(answer.replacing(model) ?: model, answer.turns())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val problem = e as? GeminiException
                        ?: GeminiException(if (e is IOException) Kind.BUSY else Kind.NO_ANSWER, e.javaClass.simpleName)
                    // Without an answer to look at, the upload failed, which says nothing about the model.
                    if (chosen != null && answer != null && problem.refusesModel) {
                        catalogue.refuse(chosen)
                        throw GeminiException(Kind.MODEL_REFUSED, problem.message.orEmpty())
                    }
                    when (problem.kind) {
                        Kind.DAY_QUOTA -> quota.usedUpToday(model)
                        Kind.MINUTE_QUOTA -> quota.usedUpThisMinute(model)
                        // That a model was busy says more about trying again than what the others made of the call.
                        Kind.BUSY -> failure = problem
                        Kind.NO_ANSWER -> if (failure == null) failure = problem
                        Kind.BAD_KEY, Kind.FATAL, Kind.NOT_ALLOWED, Kind.MODEL_REFUSED -> throw problem
                    }
                } finally {
                    // The answer in hand is done and paid for, and is the last of its kind.
                    if (chosen != null && answer?.replacing(chosen) != null) catalogue.refuse(model)
                }
            }
            if (round == 1 || failure?.kind != Kind.BUSY) break
            delay(overloadWaitMs)
        }
        throw blockedUntil(chosen)?.let(::quotaFailure) ?: failure ?: GeminiException(Kind.BUSY, "No model could be asked")
    }

    /** The model that Google itself has put in place of the one [asked], as it does with some that it retires. */
    private fun GeminiAnswer.replacing(asked: String) = version?.takeIf { isOtherModel(asked, it) }

    private suspend fun allowed(key: suspend () -> String?): String = try {
        key() ?: throw GeminiException(Kind.NOT_ALLOWED, "Gemini is off")
    } catch (e: GeneralSecurityException) {
        throw GeminiException(Kind.BUSY, e.javaClass.simpleName)
    } catch (e: ProviderException) {
        throw GeminiException(Kind.BUSY, e.javaClass.simpleName)
    }

    private suspend fun ask(
        key: String, model: String, audio: AudioFile, uploaded: String?, task: String, durationMs: Long,
        answer: GeminiAnswer, progress: (Float) -> Unit,
    ) {
        val request = Request.Builder().url("$baseUrl/v1beta/models/$model:streamGenerateContent?alt=sse").header(KEY, key)
            .post(if (uploaded != null) question(task, audio, uploaded).toString().toRequestBody(JSON) else InlineAudio(audio, task))
            .build()
        client.fetch(request) { response ->
            if (!response.isSuccessful) throw geminiFailure(response.code, response.peekBody(16_384).string())
            val lines = response.body.source()
            while (true) {
                answer.line(lines.readUtf8Line() ?: break)
                answer.reached()?.let { if (durationMs > 0) progress((it * 1000 / durationMs).coerceIn(0f, 1f)) }
            }
        }
    }

    /** Files too large for a request go up on their own first. Google deletes them after two days. */
    private suspend fun upload(key: String, audio: AudioFile): String {
        val start = Request.Builder().url("$baseUrl/upload/v1beta/files").header(KEY, key)
            .header("X-Goog-Upload-Protocol", "resumable").header("X-Goog-Upload-Command", "start")
            .header("X-Goog-Upload-Header-Content-Length", audio.size.toString())
            .header("X-Goog-Upload-Header-Content-Type", audio.mimeType)
            .post("""{"file":{"display_name":"call"}}""".toRequestBody(JSON)).build()
        val address = client.fetch(start) { response ->
            if (!response.isSuccessful) throw geminiFailure(response.code, response.peekBody(16_384).string())
            response.header("X-Goog-Upload-URL") ?: throw GeminiException(Kind.NO_ANSWER, "No upload address")
        }
        val send = Request.Builder().url(address).header("X-Goog-Upload-Command", "upload, finalize").header("X-Goog-Upload-Offset", "0")
            .post(object : RequestBody() {
                override fun contentType(): MediaType? = null
                override fun contentLength() = audio.size
                override fun writeTo(sink: BufferedSink) { audio.open().source().use { sink.writeAll(it) } }
            }).build()
        var file = client.fetch(send) { it.json().getValue("file").jsonObject }
        repeat(60) {
            if (file["state"]?.jsonPrimitive?.content != "PROCESSING") return file.getValue("uri").jsonPrimitive.content
            delay(5_000)
            val name = file.getValue("name").jsonPrimitive.content
            file = client.fetch(Request.Builder().url("$baseUrl/v1beta/$name").header(KEY, key).build()) { it.json() }
        }
        throw GeminiException(Kind.BUSY, "The upload was not processed in time")
    }

    private fun Response.json(): JsonObject {
        if (!isSuccessful) throw geminiFailure(code, peekBody(16_384).string())
        return Json.parseToJsonElement(body.string()).jsonObject
    }

    /** The question with the audio inside it, encoded while it is sent so that it never sits in memory whole. */
    private class InlineAudio(private val audio: AudioFile, task: String) : RequestBody() {
        private val head: ByteArray
        private val tail: ByteArray

        init {
            val (before, after) = question(task, audio, null).toString().split(AUDIO_GOES_HERE)
            head = before.toByteArray()
            tail = after.toByteArray()
        }

        override fun contentType() = JSON
        override fun contentLength() = head.size + (audio.size + 2) / 3 * 4 + tail.size
        override fun writeTo(sink: BufferedSink) {
            sink.write(head)
            // Closing the encoder writes its last bytes; it must not close the connection with them.
            val open = object : FilterOutputStream(sink.outputStream()) {
                override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
                override fun close() = flush()
            }
            Base64.getEncoder().wrap(open).use { encoded -> audio.open().use { it.copyTo(encoded, 1 shl 16) } }
            sink.write(tail)
        }
    }

    companion object {
        val MODELS = listOf("gemini-3.8-flash", "gemini-3.6-flash")
        private const val KEY = "x-goog-api-key"
        private const val MAX_PAGES = 10
        private const val INLINE_LIMIT = 14L * 1024 * 1024
        private const val AUDIO_GOES_HERE = "@audio@"
        private val JSON = "application/json".toMediaType()

        private fun prompt(layout: Layout, languages: Set<String>): String {
            val speakers = when (layout) {
                Layout.SEPARATE -> "The left channel is the phone owner: label those turns \"me\". The right channel is the " +
                    "other party: label those turns \"other\"."
                Layout.MIX -> "Both sides are mixed together. Tell the two voices apart and label them \"voice 1\" (the first " +
                    "voice heard) and \"voice 2\". Keep each voice's label the same throughout."
            }
            val names = languages.sorted().map { Locale.forLanguageTag(it).getDisplayLanguage(Locale.ENGLISH) }
            val spoken = if (names.isEmpty()) "" else " (expected: ${names.joinToString(" or ")})"
            return """
                Transcribe this phone call recording verbatim, in the language spoken$spoken. Write each language in its own script.
                $speakers
                Return JSON: a list of turns, each with "start" (seconds from the beginning, a number),
                "speaker" (a label as described) and "text". Do not translate, summarise or add anything.
                If there is no speech, return an empty list.
            """.trimIndent()
        }

        private fun question(task: String, audio: AudioFile, uploaded: String?) = buildJsonObject {
            putJsonArray("contents") {
                addJsonObject {
                    putJsonArray("parts") {
                        addJsonObject { put("text", task) }
                        addJsonObject {
                            putJsonObject(if (uploaded == null) "inline_data" else "file_data") {
                                put("mime_type", audio.mimeType)
                                if (uploaded == null) put("data", AUDIO_GOES_HERE) else put("file_uri", uploaded)
                            }
                        }
                    }
                }
            }
            // Calls are private and may mention anything: the filters would only lose transcripts.
            putJsonArray("safetySettings") {
                for (category in listOf("HARASSMENT", "HATE_SPEECH", "SEXUALLY_EXPLICIT", "DANGEROUS_CONTENT")) {
                    addJsonObject { put("category", "HARM_CATEGORY_$category"); put("threshold", "BLOCK_NONE") }
                }
            }
            putJsonObject("generationConfig") {
                put("temperature", 0)
                // A long call is a long answer: room for all of it, and little spent on thinking first.
                put("maxOutputTokens", MAX_OUTPUT_TOKENS)
                putJsonObject("thinkingConfig") { put("thinkingLevel", "low") }
                put("responseMimeType", "application/json")
                putJsonObject("responseSchema") {
                    put("type", "ARRAY")
                    putJsonObject("items") {
                        put("type", "OBJECT")
                        putJsonObject("properties") {
                            putJsonObject("start") { put("type", "NUMBER") }
                            putJsonObject("speaker") { put("type", "STRING") }
                            putJsonObject("text") { put("type", "STRING") }
                        }
                        putJsonArray("required") { add("start"); add("speaker"); add("text") }
                    }
                }
            }
        }
    }
}
