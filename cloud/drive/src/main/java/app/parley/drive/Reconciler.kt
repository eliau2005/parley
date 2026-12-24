package app.parley.drive

import app.parley.core.Recording
import app.parley.core.RecordingRepository
import kotlinx.coroutines.flow.first

/**
 * Makes the catalogue agree with what is in Drive. Reads Drive only; changes nothing there. For a recording with audio on
 * the phone it only keeps or clears the copy: whether a file in Drive holds the same audio is for [Uploader] to find out.
 */
internal class Reconciler(
    private val recordings: RecordingRepository,
    private val client: DriveClient,
    private val store: DriveStore,
) {
    suspend fun reconcile() {
        val query = "${DriveClient.hasProperty(RecordingFile.TYPE, RecordingFile.TYPE_RECORDING)} and trashed=false"
        // A failed page throws here, before anything has been changed.
        val copies = client.list(query).filter { it.trashed == false && it.size != null }
            .mapNotNull { file -> RecordingFile.recordingId(file)?.let { it to file } }
            .groupBy({ it.first }, { it.second })
        val library = recordings.library().first().associate { it.recording.id to it.recording }

        for ((id, files) in copies) if (id !in library)
            RecordingFile.toRecording(files.maxBy(RecordingFile::createdAt))?.let { recordings.addFromCloud(it) }
        for (known in library.values) {
            val files = copies[known.id].orEmpty()
            if (known.localUri != null) keepOrClear(known, files) else followCloudOnly(known, files)
        }
    }

    private suspend fun keepOrClear(known: Recording, files: List<DriveFile>) {
        val stored = known.remote ?: return
        // A search can lag behind an upload made moments ago, so a file it does not list is asked for itself.
        val file = files.firstOrNull { it.id == stored.fileId } ?: client.get(stored.fileId)
        val same = file != null && file.trashed != true && stored.md5 != null && file.md5Checksum == stored.md5 &&
            file.size == stored.sizeBytes && file.size == known.sizeBytes
        if (!same) recordings.setRemote(known.id, null)
    }

    private suspend fun followCloudOnly(known: Recording, files: List<DriveFile>) {
        val stored = known.remote
        // The only way back to this audio is through the account it is in; nothing seen from another one may cut it off.
        if (stored != null && !store.memory.canJudge(stored.fileId)) return
        val best = files.firstOrNull { it.id == stored?.fileId } ?: files.maxByOrNull(RecordingFile::createdAt)
        if (best != null) {
            val copy = RecordingFile.toRemoteCopy(best)
            if (copy != stored) recordings.addFromCloud(known.copy(remote = copy))
        } else if (stored != null) {
            val file = client.get(stored.fileId)
            if (file == null || file.trashed == true) recordings.setRemote(known.id, null)
        }
    }
}
