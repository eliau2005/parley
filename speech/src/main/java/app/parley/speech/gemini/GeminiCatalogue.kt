package app.parley.speech.gemini

import app.parley.core.GeminiModel
import app.parley.core.GeminiModels
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import java.time.Duration
import java.time.Instant

/**
 * The models Google last listed for the user's key, and those among the user's choices that it has refused since. Kept on
 * disk, so that the choice works offline, and so that a refusal is not asked for again each time the process starts.
 */
internal class GeminiCatalogue(private val file: File, private val now: () -> Instant = Instant::now) {
    private var listedAt = Instant.EPOCH
    private val _models = MutableStateFlow(load())
    val models: StateFlow<GeminiModels> = _models

    /** Was the list fetched within the last day? */
    @Synchronized fun isFresh() = Duration.between(listedAt, now()).let { !it.isNegative && it < Duration.ofDays(1) }

    @Synchronized fun save(listed: List<GeminiModel>) {
        listedAt = now()
        store(_models.value.copy(listed = listed))
    }

    @Synchronized fun refuse(id: String) = store(_models.value.let { it.copy(refused = it.refused + id) })

    @Synchronized fun forgetRefusals() { if (_models.value.refused.isNotEmpty()) store(_models.value.copy(refused = emptySet())) }

    /** Another key may see other models. */
    @Synchronized fun reset() {
        listedAt = Instant.EPOCH
        file.delete()
        _models.value = GeminiModels()
    }

    private fun store(models: GeminiModels) {
        file.parentFile?.mkdirs()
        file.writeText(
            JsonObject(
                mapOf(
                    "listedAt" to JsonPrimitive(listedAt.epochSecond),
                    "listed" to JsonObject(models.listed.associate { it.id to JsonPrimitive(it.name) }),
                    "refused" to JsonArray(models.refused.map(::JsonPrimitive)),
                ),
            ).toString(),
        )
        _models.value = models
    }

    private fun load(): GeminiModels = if (!file.exists()) GeminiModels() else runCatching {
        val saved = Json.parseToJsonElement(file.readText()).jsonObject
        val models = GeminiModels(
            saved.getValue("listed").jsonObject.map { (id, name) -> GeminiModel(id, name.jsonPrimitive.content) },
            saved.getValue("refused").jsonArray.map { it.jsonPrimitive.content }.toSet(),
        )
        listedAt = Instant.ofEpochSecond(saved.getValue("listedAt").jsonPrimitive.long)
        models
    }.getOrDefault(GeminiModels())
}

/**
 * The model that [entry] of Google's list describes, or null when it is not for transcribing calls. The list does not say
 * what a model takes in or gives out. By Google's documentation every general Gemini model takes audio and gives text, and
 * the specialised ones say what they are for in their names, so those are left out by name.
 */
internal fun usableModel(entry: JsonObject): GeminiModel? {
    val id = entry["name"]?.jsonPrimitive?.contentOrNull?.removePrefix("models/") ?: return null
    val methods = (entry["supportedGenerationMethods"] as? JsonArray).orEmpty().map { it.jsonPrimitive.contentOrNull }
    // A long call is a long answer.
    val room = entry["outputTokenLimit"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: Long.MAX_VALUE
    if (!id.startsWith("gemini-") || "generateContent" !in methods || room < MAX_OUTPUT_TOKENS) return null
    if (id in UNFIT || id.split('-').any { it in SPECIALISED }) return null
    return GeminiModel(id, entry["displayName"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: id)
}

/** Did a model other than the one [asked] for answer? Only the exact version of the same model may be added to its name. */
internal fun isOtherModel(asked: String, answered: String) = answered.family() != asked.family()

private fun String.family() = removePrefix("models/").replace(Regex("-(preview|exp)(-.*)?$|(-\\d{2,})+$"), "")

internal const val MAX_OUTPUT_TOKENS = 65536

private val SPECIALISED = setOf(
    "tts", "audio", "live", "image", "banana", "omni", "embedding", "robotics", "computer", "decision", "translate", "customtools",
    // Dropped whole parts of calls when it was tried, and tells speakers apart only through another API.
    "transcribe",
    // Names that Google points at another model, with another price, whenever it likes.
    "latest", "exp", "experimental",
)

private val UNFIT = setOf(
    // Every turn came back with the time 0:00.
    "gemini-3-flash-preview",
    // Google answers these with another model, at the price of that one.
    "gemini-2.5-pro", "gemini-2.5-flash", "gemini-3.5-flash", "gemini-3.7-flash", "gemini-4-argon",
)
