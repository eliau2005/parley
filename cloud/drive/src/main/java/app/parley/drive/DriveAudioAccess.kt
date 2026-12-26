package app.parley.drive

import android.net.Uri
import app.parley.core.AudioAccess
import app.parley.core.AudioFormats
import app.parley.core.BackupProblem
import app.parley.core.Recording
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/** [folder] is this class's own place in the cache; [releaseTemp] deletes nothing outside it. */
internal class DriveAudioAccess(
    private val client: DriveClient,
    private val audio: PhoneAudio,
    private val folder: File,
) : AudioAccess {

    override fun playbackUri(recording: Recording): String? =
        recording.localUri ?: recording.remote?.let { "${AudioAccess.REMOTE_SCHEME}://${it.fileId}" }

    override suspend fun openForDecoding(recording: Recording): String = withContext(Dispatchers.IO) {
        val local = recording.localUri
        val remote = recording.remote
        // The catalogue may not know yet that the local file is gone, or that its address now leads to another call.
        if (local != null && audio.isStill(recording) && (remote == null || isReadable(local))) return@withContext local
        download(
            remote?.fileId ?: throw FileNotFoundException("The recording's audio is not where the library has it"),
            AudioFormats.endingOf(recording.id),
        )
    }

    private fun isReadable(uri: String) = try {
        audio.open(uri).close()
        true
    } catch (_: LocalReadException) {
        false
    }

    private suspend fun download(fileId: String, ending: String): String {
        folder.mkdirs()
        dropAbandoned()
        val inDrive = client.get(fileId)?.takeIf { it.md5Checksum != null }
            ?: throw DriveException(BackupProblem.OTHER, "The recording is not in Drive")
        val copy = File(folder, "${UUID.randomUUID()}.$ending")
        var good = false
        try {
            client.download(fileId, copy)
            good = inDrive.holds(fingerprint { copy.inputStream() })
        } finally {
            if (!good) copy.delete()
        }
        if (!good) throw DriveException(BackupProblem.OTHER, "The download arrived damaged", transient = true)
        return Uri.fromFile(copy).toString()
    }

    /** Copies left by a process that died before releasing them. */
    private fun dropAbandoned() {
        val old = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
        folder.listFiles()?.filter { it.isFile && it.lastModified() < old }?.forEach { it.delete() }
    }

    override fun releaseTemp(uri: String) {
        val parsed = Uri.parse(uri)
        if (parsed.scheme != "file") return
        try {
            // The canonical path sees through "..", encoded or not, and through links.
            val file = File(parsed.path ?: return).canonicalFile
            if (file.parentFile == folder.canonicalFile) file.delete()
        } catch (_: IOException) {
            return // A path that cannot be resolved is not known to be ours.
        }
    }
}
