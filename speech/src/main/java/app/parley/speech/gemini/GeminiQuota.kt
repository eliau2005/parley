package app.parley.speech.gemini

import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.ZoneId

/** Remembers which models have used up their free quota, and until when. Each model has a quota of its own. */
internal class GeminiQuota(private val file: File, private val now: () -> Instant = Instant::now) {

    @Synchronized fun available(model: String): Boolean = (load()[model] ?: 0) <= now().epochSecond

    /** When the first of [models] can be asked again, or null when one can be asked now. */
    @Synchronized fun blockedUntil(models: List<String>): Instant? {
        val until = load()
        val first = models.minOf { until[it] ?: 0 }
        return Instant.ofEpochSecond(first).takeIf { first > now().epochSecond }
    }

    /** Is [until] further off than the quotas per minute reach? */
    fun isLong(until: Instant) = until > now().plusSeconds(300)

    /** Daily quotas start again at midnight Pacific time. */
    @Synchronized fun usedUpToday(model: String) =
        block(model, now().atZone(PACIFIC).toLocalDate().plusDays(1).atStartOfDay(PACIFIC).toInstant())

    @Synchronized fun usedUpThisMinute(model: String) = block(model, now().plusSeconds(60))

    @Synchronized fun reset() { file.delete() }

    private fun block(model: String, until: Instant) {
        file.parentFile?.mkdirs()
        file.writeText(Json.encodeToString(load() + (model to until.epochSecond)))
    }

    private fun load(): Map<String, Long> =
        if (file.exists()) runCatching { Json.decodeFromString<Map<String, Long>>(file.readText()) }.getOrDefault(emptyMap()) else emptyMap()

    private companion object { val PACIFIC: ZoneId = ZoneId.of("America/Los_Angeles") }
}
