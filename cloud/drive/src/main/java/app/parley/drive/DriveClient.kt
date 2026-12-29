package app.parley.drive

import app.parley.core.BackupProblem
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.buffer
import okio.source
import java.io.File
import java.io.IOException
import java.io.InputStream

/** A file as Drive describes it. Everything is nullable: what Drive did not say is unknown, never assumed. */
@Serializable
internal data class DriveFile(
    val id: String,
    val size: Long? = null,
    val md5Checksum: String? = null,
    val trashed: Boolean? = null,
    val createdTime: String? = null,
    val appProperties: Map<String, String> = emptyMap(),
)

@Serializable
internal data class NewFile(
    val name: String,
    val mimeType: String,
    val parents: List<String> = emptyList(),
    val description: String? = null,
    val appProperties: Map<String, String>,
)

internal sealed interface UploadStatus {
    data class Complete(val fileId: String) : UploadStatus
    /** Drive holds the first [received] bytes. */
    data class Incomplete(val received: Long) : UploadStatus
    /** Drive no longer knows this upload (they last a week). */
    data object Gone : UploadStatus
}

/** The Drive v3 calls Parley needs. It has no call that deletes, and [trash] is only for a bad upload just made. */
internal class DriveClient(
    private val http: DriveHttp,
    private val base: HttpUrl = "https://www.googleapis.com/".toHttpUrl(),
) {
    suspend fun accountEmail(): String? {
        val url = url("drive/v3/about").addQueryParameter("fields", "user(emailAddress)").build()
        return http.send(get(url)) { it.json(About.serializer()) }.user?.emailAddress
    }

    /** Null when there is no such file, or it is not visible to this account. */
    suspend fun get(id: String): DriveFile? =
        http.send(get(file(id).addQueryParameter("fields", FILE_FIELDS).build()), accept = setOf(404)) { r ->
            if (r.code == 404) null else r.json(DriveFile.serializer())
        }

    /** Every file matching [query], over all pages. Fails rather than return part of the list. */
    suspend fun list(query: String): List<DriveFile> {
        val found = mutableListOf<DriveFile>()
        var page: String? = null
        do {
            val url = url("drive/v3/files").addQueryParameter("q", query)
                .addQueryParameter("fields", "nextPageToken,incompleteSearch,files($FILE_FIELDS)")
                .addQueryParameter("pageSize", "1000").addQueryParameter("spaces", "drive")
            page?.let { url.addQueryParameter("pageToken", it) }
            val part = http.send(get(url.build())) { it.json(FileList.serializer()) }
            if (part.incompleteSearch) throw DriveException(BackupProblem.OTHER, "Drive returned a partial list", transient = true)
            found += part.files
            page = part.nextPageToken
        } while (page != null)
        return found
    }

    suspend fun createFolder(folder: NewFile): String {
        val request = Request.Builder().url(url("drive/v3/files").addQueryParameter("fields", "id").build())
            .post(folder.toBody()).build()
        return http.send(request, repeatable = false) { it.json(DriveFile.serializer()) }.id
    }

    /** Opens a resumable upload and returns its address. */
    suspend fun startUpload(file: NewFile, size: Long): String {
        val url = url("upload/drive/v3/files").addQueryParameter("uploadType", "resumable")
            .addQueryParameter("fields", "id").build()
        val request = Request.Builder().url(url).post(file.toBody())
            .header("X-Upload-Content-Type", file.mimeType)
            .header("X-Upload-Content-Length", size.toString()).build()
        return http.send(request) { it.header("Location") } ?: throw malformed()
    }

    /** Puts new content in a file that is already there. Drive keeps the earlier one as a revision for a while. */
    suspend fun replaceContent(id: String, mimeType: String, bytes: ByteArray) {
        val url = url("upload/drive/v3/files").addPathSegment(id).addQueryParameter("uploadType", "media")
            .addQueryParameter("fields", "id").build()
        http.send(Request.Builder().url(url).patch(bytes.toRequestBody(mimeType.toMediaType())).build()) { }
    }

    suspend fun uploadStatus(session: String, size: Long): UploadStatus = put(session, "bytes */$size", ByteArray(0).toRequestBody())

    /** Sends everything from [offset] on. [open] is read on a network thread; [onSent] gets the total sent so far. */
    suspend fun sendBytes(session: String, open: () -> InputStream, offset: Long, size: Long, onSent: (Long) -> Unit): UploadStatus =
        put(session, "bytes $offset-${size - 1}/$size", TailBody(open, offset, size, onSent))

    private suspend fun put(session: String, range: String, body: RequestBody): UploadStatus {
        val request = Request.Builder().url(session).put(body).header("Content-Range", range).build()
        // After a server error the upload must first ask how much arrived, so this is not simply repeated.
        return http.send(request, accept = setOf(308, 404, 410), repeatable = false) { r ->
            when (r.code) {
                308 -> UploadStatus.Incomplete(r.header("Range")?.substringAfterLast('-')?.toLongOrNull()?.plus(1) ?: 0)
                404, 410 -> UploadStatus.Gone
                else -> UploadStatus.Complete(r.json(DriveFile.serializer()).id)
            }
        }
    }

    /** Drive keeps trashed files for 30 days. */
    suspend fun trash(id: String) {
        val request = Request.Builder().url(file(id).addQueryParameter("fields", "id").build())
            .patch("""{"trashed":true}""".toRequestBody(JSON)).build()
        http.send(request) { }
    }

    suspend fun download(id: String, to: File) {
        http.send(media(id)) { r ->
            val source = r.body.byteStream()
            to.outputStream().use { source.copyTo(it) }
        }
    }

    /** A small file as a whole. Null when it is gone. One of more than [limit] bytes comes back empty: it is none of ours. */
    suspend fun content(id: String, limit: Long): ByteArray? = http.send(media(id), accept = setOf(404)) { r ->
        val source = r.body.source()
        when {
            r.code == 404 -> null
            source.request(limit + 1) -> ByteArray(0)
            else -> source.readByteArray()
        }
    }

    /** The bytes from [position], at most [length] when given. 416 comes back as a response. */
    fun stream(id: String, position: Long, length: Long?): Response {
        val range = "bytes=$position-" + (length?.let { position + it - 1 } ?: "")
        return http.open(media(id).newBuilder().header("Range", range).build(), accept = setOf(416))
    }

    private fun url(path: String) = base.newBuilder().addPathSegments(path)
    private fun file(id: String) = url("drive/v3/files").addPathSegment(id)
    private fun get(url: HttpUrl) = Request.Builder().url(url).build()
    private fun media(id: String) = get(file(id).addQueryParameter("alt", "media").build())
    private fun NewFile.toBody() = json.encodeToString(NewFile.serializer(), this).toRequestBody(JSON)

    private fun <T> Response.json(type: DeserializationStrategy<T>): T = try {
        json.decodeFromString(type, body.string())
    } catch (_: SerializationException) {
        throw malformed()
    }

    private fun malformed() = DriveException(BackupProblem.OTHER, "Drive's answer was not understood")

    companion object {
        const val FOLDER_TYPE = "application/vnd.google-apps.folder"
        private const val FILE_FIELDS = "id,size,md5Checksum,trashed,createdTime,appProperties"
        private val JSON = "application/json; charset=UTF-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

        fun hasProperty(key: String, value: String): String {
            val escaped = value.replace("\\", "\\\\").replace("'", "\\'")
            return "appProperties has { key='$key' and value='$escaped' }"
        }
    }
}

@Serializable private data class About(val user: User? = null)
@Serializable private data class User(val emailAddress: String? = null)

@Serializable
private data class FileList(
    val files: List<DriveFile> = emptyList(),
    val nextPageToken: String? = null,
    val incompleteSearch: Boolean = false,
)

/** The phone's file from [offset] to [size]. Bytes added to the file meanwhile are not sent. */
private class TailBody(
    private val open: () -> InputStream,
    private val offset: Long,
    private val size: Long,
    private val onSent: (Long) -> Unit,
) : RequestBody() {
    override fun contentType() = null
    override fun contentLength() = size - offset

    /** Keeps OkHttp from quietly sending the same range twice after a cut. */
    override fun isOneShot() = true

    override fun writeTo(sink: BufferedSink) {
        local { open().source().buffer() }.use { input ->
            local { input.skip(offset) }
            val buffer = ByteArray(64 * 1024)
            var sent = offset
            while (sent < size) {
                val n = local { input.read(buffer, 0, minOf(buffer.size.toLong(), size - sent).toInt()) }
                if (n < 0) throw LocalReadException(null)
                sink.write(buffer, 0, n)
                sent += n
                onSent(sent)
            }
        }
    }

    private inline fun <T> local(read: () -> T): T = try {
        read()
    } catch (e: IOException) {
        throw e as? LocalReadException ?: LocalReadException(e)
    }
}
