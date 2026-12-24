package app.parley.update

import app.parley.core.UpdateProblem
import app.parley.core.UpdateStage
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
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
import java.io.IOException
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

private const val INSTALLED = 1_000L

class UpdaterTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = MockWebServer()
    private val apk = ByteArray(200_000) { (it * 31).toByte() }
    private var now = Instant.parse("2026-12-25T10:00:00Z")
    private var verdict: UpdateProblem? = null
    private var free = Long.MAX_VALUE
    private val dir by lazy { File(folder.root, "update") }
    private lateinit var updater: Updater

    @Before fun setUp() { server.start(); start() }
    @After fun tearDown() = server.close()

    /** As after the process was started again. */
    private fun start(installed: Long = INSTALLED) {
        val clock = object : Clock() {
            override fun instant() = now
            override fun getZone() = ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId) = this
        }
        val http = OkHttpClient()
        val releases = GitHubReleases(http, server.url("/latest").toString(), clock, server.url("/files/").toString())
        updater = Updater(releases, http, UpdateStore(dir), { verdict }, installed, true, clock) { free }
    }

    private val state get() = updater.state.value
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun release(
        version: String = "0.2.0", digest: String? = "sha256:${sha(apk)}", url: String = server.url("/files/parley.apk").toString(),
        extra: String = "", name: String = "parley-$version.apk", etag: String = "\"$version\"",
    ) {
        val quoted = digest?.let { "\"$it\"" }
        server.enqueue(MockResponse.Builder().addHeader("ETag", etag).body(
            """{"tag_name":"v$version","body":"### New\r\n- Faster\r\n\r\n---\r\nSHA-256: x","draft":false,"unknown":1,$extra
               "assets":[{"name":"$name.sha256","size":80,"browser_download_url":"x"},
               {"name":"$name","size":${apk.size},"digest":$quoted,"browser_download_url":"$url"}]}""",
        ).build())
    }

    private fun file(bytes: ByteArray = apk, code: Int = 200) =
        server.enqueue(MockResponse.Builder().code(code).body(Buffer().write(bytes)).build())

    private fun answer(code: Int, vararg headers: Pair<String, String>) =
        server.enqueue(MockResponse.Builder().code(code).apply { headers.forEach { addHeader(it.first, it.second) } }.build())

    private suspend fun makeReady() { release(); updater.check(); file(); updater.download() }

    @Test fun `finds, downloads and checks a newer release`() = runTest {
        release()
        updater.check()
        assertEquals("0.2.0", state.update?.version)
        assertEquals("only what is meant for the app", "### New\n- Faster", state.update?.notes)
        assertEquals(UpdateStage.AVAILABLE, state.stage)
        assertEquals(now, state.lastCheckedAt)
        assertTrue(updater.wantsDownload)
        file()
        updater.download()
        assertEquals(UpdateStage.READY, state.stage)
        assertFalse(updater.wantsDownload)
        assertArrayEquals(apk, updater.checkedApk()?.readBytes())
    }

    @Test fun `says nothing about the user or the phone`() = runTest {
        release()
        updater.check()
        val request = server.takeRequest()
        assertEquals("Parley", request.headers["User-Agent"])
        assertNull(request.headers["Authorization"])
        assertNull(request.url.query)
    }

    @Test fun `only a higher number is newer`() = runTest {
        listOf("0.1.0", "0.0.999").forEach { release(it); updater.check(); assertNull(it, state.update) }
        listOf("0.1.1" to 1_001L, "0.12.3" to 12_003L, "1.0.0" to 1_000_000L).forEach { (version, code) ->
            release(version)
            updater.check()
            assertEquals(code, UpdateStore(dir).memory.release?.code)
        }
    }

    @Test fun `a release it could not install safely is not offered`() = runTest {
        release(digest = null); updater.check(); assertNull(state.update)
        release(digest = "md5:123"); updater.check(); assertNull(state.update)
        release(url = "https://example.com/parley.apk"); updater.check(); assertNull(state.update)
        release(name = "parley.zip"); updater.check(); assertNull(state.update)
        release(version = "0.2.0-beta"); updater.check(); assertNull(state.update)
        release(extra = "\"prerelease\":true,"); updater.check(); assertNull(state.update)
        assertNull(state.problem)
    }

    @Test fun `an unchanged answer keeps what is known`() = runTest {
        release()
        updater.check()
        server.takeRequest()
        now += Duration.ofDays(1)
        answer(304)
        updater.check()
        assertEquals("\"0.2.0\"", server.takeRequest().headers["If-None-Match"])
        assertEquals("0.2.0", state.update?.version)
        assertEquals(now, state.lastCheckedAt)
    }

    @Test fun `no network and server trouble keep what is known`() = runTest {
        makeReady()
        answer(502)
        updater.check()
        assertEquals(UpdateProblem.NO_NETWORK, state.problem)
        server.enqueue(MockResponse.Builder().body("<html>Sign in to Wi-Fi").build())
        updater.check()
        assertEquals(UpdateProblem.NO_NETWORK, state.problem)
        assertEquals(UpdateStage.READY, state.stage)
        assertFalse(state.checking)
    }

    @Test fun `a rate limit is respected, also after a restart`() = runTest {
        answer(403, "X-RateLimit-Reset" to "${now.epochSecond + 1_800}")
        updater.check()
        assertEquals(UpdateProblem.RATE_LIMITED, state.problem)
        start()
        now += Duration.ofMinutes(29)
        updater.check()
        assertEquals("did not ask", 1, server.requestCount)
        now += Duration.ofMinutes(2)
        release()
        updater.check()
        assertEquals("0.2.0", state.update?.version)
        answer(429, "Retry-After" to "999999999")
        updater.check()
        now += Duration.ofDays(1)
        release()
        updater.check()
        assertNull("never more than a day", state.problem)
    }

    @Test fun `continues a download that was cut, also after a restart`() = runTest {
        release()
        updater.check()
        val part = File(dir, "${sha(apk)}.part").apply { writeBytes(apk.copyOf(50_000)) }
        start()
        file(apk.copyOfRange(50_000, 120_000), 206)
        assertThrows(IOException::class.java) { kotlinx.coroutines.runBlocking { updater.download() } }
        assertEquals(UpdateProblem.NO_NETWORK, state.problem)
        assertEquals(120_000, part.length())
        file(apk.copyOfRange(120_000, apk.size), 206)
        updater.download()
        assertEquals(UpdateStage.READY, state.stage)
        server.takeRequest()
        assertEquals("bytes=50000-", server.takeRequest().headers["Range"])
        assertEquals("bytes=120000-", server.takeRequest().headers["Range"])
    }

    @Test fun `a server that ignores the range starts over`() = runTest {
        release()
        updater.check()
        File(dir, "${sha(apk)}.part").writeBytes(ByteArray(50_000))
        file()
        updater.download()
        assertEquals(UpdateStage.READY, state.stage)
    }

    @Test fun `a wrong file is deleted and not fetched again by itself`() = runTest {
        release()
        updater.check()
        file(ByteArray(apk.size))
        updater.download()
        assertEquals(UpdateProblem.NOT_VERIFIED, state.problem)
        assertEquals(UpdateStage.AVAILABLE, state.stage)
        assertEquals(listOf("update.json"), dir.list()?.toList())
        assertFalse(updater.wantsDownload)
        release()
        updater.check()
        assertFalse("the same file", updater.wantsDownload)
        file()
        updater.download()
        assertEquals("by hand it may try", UpdateStage.READY, state.stage)
    }

    @Test fun `a file that is not signed like this app is deleted`() = runTest {
        verdict = UpdateProblem.NOT_VERIFIED
        makeReady()
        assertEquals(UpdateProblem.NOT_VERIFIED, state.problem)
        assertEquals(listOf("update.json"), dir.list()?.toList())
        assertNull(updater.checkedApk())
    }

    @Test fun `a file changed after the download is not installed`() = runTest {
        makeReady()
        File(dir, "parley.apk").writeBytes(ByteArray(apk.size))
        assertNull(updater.checkedApk())
        assertEquals(UpdateProblem.NOT_VERIFIED, state.problem)
        assertEquals(UpdateStage.AVAILABLE, state.stage)
    }

    @Test fun `a withdrawn release goes away with its file`() = runTest {
        makeReady()
        release("0.1.0")
        updater.check()
        assertNull(state.update)
        assertEquals(listOf("update.json"), dir.list()?.toList())

        makeReady()
        answer(404)
        updater.check()
        assertNull("no release at all", state.update)

        release()
        updater.check()
        answer(404)
        updater.download()
        assertNull("the file is gone", state.update)
        assertFalse(updater.wantsDownload)
    }

    @Test fun `a newer release replaces one already downloaded`() = runTest {
        makeReady()
        release("0.3.0", digest = "sha256:" + "a".repeat(64))
        updater.check()
        assertEquals("0.3.0", state.update?.version)
        assertEquals(UpdateStage.AVAILABLE, state.stage)
        assertFalse(File(dir, "parley.apk").exists())
    }

    @Test fun `stays ready after a restart, and is cleared once installed`() = runTest {
        makeReady()
        start()
        assertEquals(UpdateStage.READY, state.stage)
        start(installed = 2_000)
        assertNull(state.update)
        assertEquals(listOf("update.json"), dir.list()?.toList())
    }

    @Test fun `needs room for the file and the installer's copy`() = runTest {
        release()
        updater.check()
        free = apk.size * 2L - 1
        updater.download()
        assertEquals(UpdateProblem.NO_SPACE, state.problem)
        assertEquals(1, server.requestCount)
    }

    @Test fun `damaged notes about updates count as none`() = runTest {
        dir.mkdirs()
        File(dir, "update.json").writeText("{")
        start()
        makeReady()
        assertEquals(UpdateStage.READY, state.stage)
    }
}
