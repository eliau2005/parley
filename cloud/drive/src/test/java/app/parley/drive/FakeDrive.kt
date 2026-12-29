package app.parley.drive

import kotlinx.serialization.json.Json
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okio.Buffer
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

internal fun md5(bytes: ByteArray) = MessageDigest.getInstance("MD5").digest(bytes).toHex()

/** Enough of Drive v3 to run the real client against: files, private properties, paging and resumable uploads. */
internal class FakeDrive : Dispatcher() {
    class Stored(
        val id: String, val name: String, val type: String, var bytes: ByteArray, val props: Map<String, String>,
        val parents: List<String>, var trashed: Boolean = false, var md5: String? = md5(bytes),
        val created: String = "2026-12-01T10:00:00Z", var size: Long? = bytes.size.toLong(),
    )
    private class Session(val meta: NewFile, val size: Long) { val got = ByteArrayOutputStream(); var doneId: String? = null }

    val server = MockWebServer().also { it.dispatcher = this; it.start() }
    val files = CopyOnWriteArrayList<Stored>()
    val requests = CopyOnWriteArrayList<String>()
    private val sessions = mutableMapOf<String, Session>()
    private var nextId = 0

    /** Answers instead of Drive when it returns something. */
    @Volatile var intercept: (RecordedRequest) -> MockResponse? = { null }
    /** Uploads keep only this many bytes of the next request, and then the connection breaks. */
    @Volatile var cutUploadAfter: Int? = null
    @Volatile var corruptUploads = false
    /** So many questions about a file are answered without its checksum. */
    @Volatile var checksumDelay = 0
    /** Drive has every byte of an upload but takes this many more requests to say it is finished. */
    @Volatile var finishDelay = 0
    @Volatile var email = "me@example.com"
    /** New files do not show up in searches, as happens for a moment in the real Drive. */
    @Volatile var searchLags = false
    @Volatile var pageSize = 1000
    @Volatile var validToken = "token-1"

    val recordings get() = files.filter { "parley_id" in it.props && !it.trashed }
    val transcripts get() = files.filter { it.props["parley_type"] == "transcript" && !it.trashed }
    val folders get() = files.filter { it.type == DriveClient.FOLDER_TYPE }
    fun count(prefix: String) = requests.count { it.startsWith(prefix) }

    fun add(id: String, bytes: ByteArray, props: Map<String, String>, created: String = "2026-12-01T10:00:00Z") =
        Stored(id, "name", "audio/ogg", bytes, props, emptyList(), created = created).also { files += it }

    @Synchronized
    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath
        requests += "${request.method} $path"
        intercept(request)?.let { return it }
        if (path.startsWith("/session/")) return upload(request, path.removePrefix("/session/"))
        if (request.headers["Authorization"] != "Bearer $validToken") return error(401, "authError")
        return when {
            path == "/drive/v3/about" -> ok("""{"user":{"emailAddress":"$email"}}""")
            path == "/upload/drive/v3/files" -> start(request)
            path.startsWith("/upload/drive/v3/files/") -> replace(request, files.firstOrNull { it.id == path.substringAfterLast('/') })
            path == "/drive/v3/files" && request.method == "GET" -> search(request)
            path == "/drive/v3/files" -> {
                val meta = json.decodeFromString(NewFile.serializer(), request.body!!.utf8())
                ok("""{"id":"${store(meta, ByteArray(0)).id}"}""")
            }
            else -> one(request, files.firstOrNull { it.id == path.substringAfterLast('/') })
        }
    }

    private fun one(request: RecordedRequest, file: Stored?): MockResponse = when {
        file == null -> error(404, "notFound")
        request.method == "PATCH" -> { file.trashed = true; ok("""{"id":"${file.id}"}""") }
        request.url.queryParameter("alt") == "media" -> media(request, file)
        checksumDelay > 0 -> { checksumDelay--; ok(describe(file).replace("md5Checksum", "notYet")) }
        else -> ok(describe(file))
    }

    private fun replace(request: RecordedRequest, file: Stored?): MockResponse {
        if (file == null) return error(404, "notFound")
        file.bytes = request.body!!.toByteArray()
        file.size = file.bytes.size.toLong()
        file.md5 = md5(file.bytes)
        return ok("""{"id":"${file.id}"}""")
    }

    private fun media(request: RecordedRequest, file: Stored): MockResponse {
        val range = request.headers["Range"]?.removePrefix("bytes=") ?: return MockResponse.Builder().body(Buffer().write(file.bytes)).build()
        val from = range.substringBefore('-').toInt()
        if (from >= file.bytes.size) return MockResponse.Builder().code(416).build()
        val to = range.substringAfter('-').toIntOrNull()?.coerceAtMost(file.bytes.size - 1) ?: (file.bytes.size - 1)
        return MockResponse.Builder().code(206).body(Buffer().write(file.bytes, from, to - from + 1)).build()
    }

    private fun search(request: RecordedRequest): MockResponse {
        val q = request.url.queryParameter("q")!!
        val (key, value) = Regex("""key='(.*?)' and value='((?:[^'\\]|\\.)*)'""").find(q)!!.destructured
        val wanted = value.replace(Regex("""\\(.)"""), "$1")
        val all = if (searchLags) emptyList() else files.filter { it.props[key] == wanted && !it.trashed }
        val from = request.url.queryParameter("pageToken")?.toInt() ?: 0
        val next = (from + pageSize).takeIf { it < all.size }
        val page = all.drop(from).take(pageSize).joinToString(",", transform = ::describe)
        return ok("""{"files":[$page]${next?.let { ""","nextPageToken":"$it"""" }.orEmpty()}}""")
    }

    private fun start(request: RecordedRequest): MockResponse {
        val id = "s${++nextId}"
        sessions[id] = Session(json.decodeFromString(NewFile.serializer(), request.body!!.utf8()), request.headers["X-Upload-Content-Length"]!!.toLong())
        return MockResponse.Builder().addHeader("Location", server.url("/session/$id").toString()).build()
    }

    private fun upload(request: RecordedRequest, id: String): MockResponse {
        val session = sessions[id] ?: return error(404, "notFound")
        val body = request.body?.toByteArray() ?: ByteArray(0)
        val range = request.headers["Content-Range"]!!.removePrefix("bytes ")
        if (!range.startsWith("*")) {
            check(range.substringBefore('-').toInt() == session.got.size()) { "sent from the wrong place" }
            check(body.isNotEmpty()) { "an empty range" }
            val cut = cutUploadAfter.also { cutUploadAfter = null }
            session.got.write(body, 0, cut ?: body.size)
            if (cut != null) return MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
        }
        if (session.got.size() < session.size || finishDelay-- > 0) return MockResponse.Builder().code(308)
            .apply { if (session.got.size() > 0) addHeader("Range", "bytes=0-${session.got.size() - 1}") }.build()
        val done = session.doneId ?: store(session.meta, session.got.toByteArray()).also { if (corruptUploads) it.md5 = "0".repeat(32) }.id
        session.doneId = done
        return ok("""{"id":"$done"}""")
    }

    private fun store(meta: NewFile, bytes: ByteArray) =
        Stored("f${++nextId}", meta.name, meta.mimeType, bytes, meta.appProperties, meta.parents, created = START.plusSeconds(nextId.toLong()).toString()).also { files += it }

    private fun describe(f: Stored): String {
        val props = f.props.entries.joinToString(",") { (k, v) -> "${Json.encodeToString(k)}:${Json.encodeToString(v)}" }
        return listOfNotNull(
            """"id":"${f.id}"""", f.size?.let { """"size":"$it"""" }, f.md5?.let { """"md5Checksum":"$it"""" },
            """"trashed":${f.trashed}""", """"createdTime":"${f.created}"""", """"appProperties":{$props}""",
        ).joinToString(",", "{", "}")
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun ok(body: String) = MockResponse.Builder().body(body).build()
        fun error(code: Int, reason: String) =
            MockResponse.Builder().code(code).body("""{"error":{"code":$code,"errors":[{"reason":"$reason"}]}}""").build()
        fun drop() = MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
    }
}
