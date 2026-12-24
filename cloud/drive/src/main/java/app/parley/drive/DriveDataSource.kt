package app.parley.drive

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import okhttp3.Response
import okio.BufferedSource
import java.io.IOException

/** Streams `parley-drive://<fileId>` from Drive, from any position. */
@OptIn(UnstableApi::class)
internal class DriveDataSource(private val client: DriveClient) : BaseDataSource(/* isNetwork = */ true) {
    private var uri: Uri? = null
    private var response: Response? = null
    private var source: BufferedSource? = null
    private var remaining = 0L
    private var started = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        uri = dataSpec.uri
        // Not Uri.getHost: Drive ids are case sensitive and may hold characters a host may not.
        val fileId = dataSpec.uri.encodedAuthority?.takeIf(String::isNotEmpty)
            ?: throw DataSourceException(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
        val wanted = dataSpec.length.takeIf { it != C.LENGTH_UNSET.toLong() }

        val answer = client.stream(fileId, dataSpec.position, wanted)
        response = answer
        if (answer.code == 416) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        val body = answer.body.source()
        source = body
        var length = answer.body.contentLength()
        if (answer.code != 206) {
            // The range was ignored and the file comes from its start.
            body.skip(dataSpec.position)
            if (length >= 0) length -= dataSpec.position
        }
        remaining = when {
            wanted == null -> if (length >= 0) length else C.LENGTH_UNSET.toLong()
            length >= 0 -> minOf(wanted, length)
            else -> wanted
        }
        started = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val unknown = remaining == C.LENGTH_UNSET.toLong()
        val most = if (unknown) length else minOf(length.toLong(), remaining).toInt()
        val n = checkNotNull(source) { "read before open" }.read(buffer, offset, most)
        if (n < 0) {
            if (unknown) return C.RESULT_END_OF_INPUT
            throw IOException("Drive ended the stream early")
        }
        if (!unknown) remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        source = null
        response?.close()
        response = null
        if (started) {
            started = false
            transferEnded()
        }
    }

    class Factory(private val client: DriveClient) : DataSource.Factory {
        override fun createDataSource(): DataSource = DriveDataSource(client)
    }
}
