package app.parley.update

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.Instant

/** A release that Parley can install. [sha256] is the one GitHub computed when the file was uploaded. */
@Serializable
internal data class Release(
    val version: String, val code: Long, val notes: String, val url: String, val bytes: Long, val sha256: String,
)

internal sealed interface Answer {
    /** [release] is null when there is none, or when the newest one has nothing this app could install. */
    data class Newest(val release: Release?, val etag: String?) : Answer
    data object Unchanged : Answer
    data class AskLater(val at: Instant) : Answer
}

/**
 * The newest stable release, from GitHub's public API. Drafts and pre-releases are never "latest" there. The request says
 * nothing about the user or the phone, and carries no token.
 */
internal class GitHubReleases(
    private val http: OkHttpClient,
    private val latest: String,
    private val clock: Clock,
    /** Where files may come from. */
    private val files: String = "https://github.com/",
) {
    /** Throws [IOException] when there is no usable answer. */
    suspend fun newest(etag: String?): Answer {
        val request = Request.Builder().url(latest)
            .header("Accept", "application/vnd.github+json").header("User-Agent", "Parley")
            .apply { if (etag != null) header("If-None-Match", etag) }.build()
        return http.fetch(request) { response ->
            when {
                response.isSuccessful -> Answer.Newest(read(response.body.string()), response.header("ETag"))
                response.code == 304 -> Answer.Unchanged
                response.code == 404 -> Answer.Newest(null, null)
                response.code == 403 || response.code == 429 -> Answer.AskLater(response.nextTry())
                else -> throw IOException("GitHub answered ${response.code}")
            }
        }
    }

    private fun Response.nextTry(): Instant {
        val now = clock.instant()
        val told = header("Retry-After")?.toLongOrNull()?.let(now::plusSeconds)
            ?: header("X-RateLimit-Reset")?.toLongOrNull()?.let(Instant::ofEpochSecond)
        // Within reason, so that a strange answer cannot stop the checks for good.
        return (told ?: now + HOUR).coerceIn(now + Duration.ofMinutes(1), now + Duration.ofDays(1))
    }

    private fun read(body: String): Release? {
        val latest = try { json.decodeFromString<LatestRelease>(body) } catch (e: SerializationException) { throw IOException(e) }
        val (major, minor, patch) = TAG.matchEntire(latest.tag)?.destructured ?: return null
        val apk = latest.assets.singleOrNull { it.name.endsWith(".apk") } ?: return null
        val sha256 = apk.digest?.removePrefix("sha256:")?.takeIf { SHA256.matches(it) } ?: return null
        if (latest.draft || latest.prerelease || !apk.url.startsWith(files) || apk.size <= 0) return null
        return Release(
            "$major.$minor.$patch", major.toLong() * 1_000_000 + minor.toLong() * 1_000 + patch.toLong(),
            notes(latest.body.orEmpty()), apk.url, apk.size, sha256,
        )
    }

    /** Below the line are the checksum and how to verify, for people who download by hand. */
    private fun notes(body: String) = body.replace("\r\n", "\n").substringBefore("\n---\n").trim()

    companion object {
        fun latestUrl(repository: String) = "https://api.github.com/repos/$repository/releases/latest"
        private val TAG = Regex("""v(\d{1,3})\.(\d{1,3})\.(\d{1,3})""")
        private val SHA256 = Regex("[0-9a-f]{64}")
        private val HOUR = Duration.ofHours(1)
        private val json = Json { ignoreUnknownKeys = true }
    }
}

@Serializable
private data class LatestRelease(
    @SerialName("tag_name") val tag: String, val body: String? = null, val draft: Boolean = false,
    val prerelease: Boolean = false, val assets: List<Asset> = emptyList(),
)

@Serializable
private data class Asset(
    val name: String, val size: Long, val digest: String? = null, @SerialName("browser_download_url") val url: String,
)
