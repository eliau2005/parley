package app.parley.speech.gemini

import app.parley.speech.transcript.VoicedTurn
import app.parley.speech.voice.VoiceTrack
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs

/** Why Gemini gave no transcript. The message never holds anything from the call or the key. */
internal class GeminiException(
    val kind: Kind, message: String,
    /** Would every other call end the same way with this model? */
    val refusesModel: Boolean = false,
) : Exception(message) {
    enum class Kind {
        /** Every model is over its quota, for the day or just for a minute. */
        DAY_QUOTA, MINUTE_QUOTA,
        /** Overloaded or out of reach. It has nothing to do with this call and will pass. */
        BUSY,
        /** This model made nothing of this call. Another model or the phone's own may. */
        NO_ANSWER,
        /** Too long an answer. Other models have the same limit. */
        FATAL,
        BAD_KEY,
        /** Google does not let this key use the model that the user chose. */
        MODEL_REFUSED,
        /** Turned off, or the key removed, before the audio was sent. */
        NOT_ALLOWED,
    }
}

internal data class GeminiTurn(val start: Float, val speaker: String, val text: String)

/** Puts the answer together from the lines of the event stream. */
internal class GeminiAnswer {
    private val text = StringBuilder()

    /** The model that Google says has answered, which may not be the one that was asked. */
    var version: String? = null
        private set

    fun line(line: String) {
        if (!line.startsWith("data:")) return
        val event = try {
            Json.parseToJsonElement(line.substring(5)).jsonObject
        } catch (_: SerializationException) {
            throw GeminiException(GeminiException.Kind.NO_ANSWER, "Unreadable answer")
        }
        event["error"]?.let { error ->
            val code = (error as? JsonObject)?.get("code")?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 500
            throw geminiFailure(code, error.toString())
        }
        event["modelVersion"]?.jsonPrimitive?.contentOrNull?.let { version = it }
        val candidate = (event["candidates"] as? JsonArray)?.firstOrNull()?.jsonObject ?: return
        (candidate["content"] as? JsonObject)?.get("parts")?.jsonArray?.forEach { part ->
            // Thoughts are not part of the answer.
            if (part.jsonObject["thought"]?.jsonPrimitive?.contentOrNull != "true") {
                part.jsonObject["text"]?.jsonPrimitive?.contentOrNull?.let(text::append)
            }
        }
        when (val reason = candidate["finishReason"]?.jsonPrimitive?.contentOrNull) {
            null, "STOP", "FINISH_REASON_UNSPECIFIED" -> Unit
            "MAX_TOKENS" -> throw GeminiException(GeminiException.Kind.FATAL, "The answer was cut short")
            else -> throw GeminiException(GeminiException.Kind.NO_ANSWER, "Stopped: $reason")
        }
    }

    /** How far into the call the answer has got, in seconds. */
    fun reached(): Float? {
        val at = text.lastIndexOf("\"start\"").takeIf { it >= 0 } ?: return null
        return START.find(text, at)?.groupValues?.get(1)?.toFloatOrNull()
    }

    /** Never empty: a call without any speech is rare, and an empty answer to one with speech is not. */
    fun turns(): List<GeminiTurn> {
        if (text.isBlank()) throw GeminiException(GeminiException.Kind.NO_ANSWER, "No answer")
        return try {
            Json.parseToJsonElement(text.toString()).jsonArray.mapNotNull(::turn).sortedBy { it.start }
                .ifEmpty { throw GeminiException(GeminiException.Kind.NO_ANSWER, "No turns") }
        } catch (_: IllegalArgumentException) {
            throw GeminiException(GeminiException.Kind.NO_ANSWER, "Unreadable answer")
        }
    }

    private fun turn(element: JsonElement): GeminiTurn? {
        val turn = element.jsonObject
        val said = turn["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (said.isEmpty()) return null
        val start = turn["start"]?.jsonPrimitive?.contentOrNull?.toFloatOrNull()?.takeIf { it >= 0 } ?: 0f
        return GeminiTurn(start, turn["speaker"]?.jsonPrimitive?.contentOrNull.orEmpty(), said)
    }

    private companion object { val START = Regex("\"start\"\\s*:\\s*(\\d+(?:\\.\\d+)?)") }
}

internal fun geminiFailure(status: Int, body: String): GeminiException {
    val kind = when {
        status == 429 && "PerMinute" in body && "PerDay" !in body -> GeminiException.Kind.MINUTE_QUOTA
        status == 429 -> GeminiException.Kind.DAY_QUOTA
        status == 401 || status == 403 || "API_KEY_INVALID" in body || "API key not valid" in body -> GeminiException.Kind.BAD_KEY
        status >= 500 || status == 408 -> GeminiException.Kind.BUSY
        else -> GeminiException.Kind.NO_ANSWER
    }
    return GeminiException(kind, "HTTP $status", refusesModel(status, body))
}

/** Retired, without any free quota on a free key, only for paying projects, or not made for such a request. */
private fun refusesModel(status: Int, body: String) = when (status) {
    404, 402 -> true
    429 -> NO_QUOTA_AT_ALL.containsMatchIn(body)
    400 -> "FAILED_PRECONDITION" in body || NOT_FOR_THIS_MODEL.containsMatchIn(body)
    else -> false
}

private val NO_QUOTA_AT_ALL = Regex("\\blimit: 0\\b(?!\\.)")
private val NOT_FOR_THIS_MODEL = Regex("not (enabled|supported) (for|by|in|with) (this model|models?/)", RegexOption.IGNORE_CASE)

/**
 * Decides whose each of Gemini's turns is from [track], our own record of who spoke when. Gemini's times are off by up to
 * a second, so in short turns its own labels help: they carry the weight of a few moments, as far as they agree with
 * [track] over the whole call.
 */
internal fun nameTurns(turns: List<GeminiTurn>, track: VoiceTrack, durationMs: Long): List<VoicedTurn> {
    if (turns.isEmpty()) return emptyList()
    val seconds = durationMs / 1000f
    val starts = turns.map { it.start.coerceAtMost(seconds) }
    val ends = turns.indices.map { i ->
        // Not simply until the next turn, which may come after a long silence.
        val spoken = starts[i] + 1.5f + turns[i].text.length / 8f
        minOf(spoken, starts.getOrElse(i + 1) { seconds }).coerceAtLeast(starts[i])
    }
    val evidence = turns.indices.map { track.evidence(starts[it], ends[it]) }
    val leaning = turns.indices.groupBy { turns[it].speaker }.mapValues { (_, own) ->
        val total = own.sumOf { abs(evidence[it]) }
        if (total == 0) 0f else own.sumOf { evidence[it] }.toFloat() / total
    }
    val out = mutableListOf<VoicedTurn>()
    for (i in turns.indices) {
        val score = evidence[i] + LABEL_WEIGHT * leaning.getValue(turns[i].speaker)
        val first = if (track.isEmpty || score == 0f) turns[i].speaker == turns[0].speaker else score > 0
        val startMs = (starts[i] * 1000).toLong()
        val endMs = (ends[i] * 1000).toLong()
        val last = out.lastOrNull()
        if (last != null && last.first == first && startMs - last.startMs < 30_000) {
            out[out.size - 1] = last.copy(endMs = endMs, text = last.text + " " + turns[i].text)
        } else {
            out += VoicedTurn(startMs, endMs, first, turns[i].text)
        }
    }
    return out
}

private const val LABEL_WEIGHT = 3f
