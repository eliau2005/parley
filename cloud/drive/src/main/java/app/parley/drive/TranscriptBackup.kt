package app.parley.drive

import app.parley.core.BackupProblem
import app.parley.core.Recording
import app.parley.core.RecordingRepository
import app.parley.core.Transcript
import app.parley.core.TranscriptRepository
import kotlinx.coroutines.flow.first
import java.security.MessageDigest

/**
 * Keeps one file in Drive for each transcript that has words. It compares the whole library with the checksums Drive gives,
 * so a correction, a file deleted in Drive and a run cut short are all put right by the next run. It never removes a file.
 */
internal class TranscriptBackup(
    private val recordings: RecordingRepository,
    private val transcripts: TranscriptRepository,
    private val client: DriveClient,
    private val store: DriveStore,
    private val status: BackupStatus,
    /** The content of the file for a transcript. */
    private val write: (Recording, Transcript) -> ByteArray,
) {
    /** Returns the last problem that concerned a single transcript. One that concerns them all is thrown. */
    suspend fun run(folders: DriveFolders, goOn: suspend () -> Boolean): BackupProblem? {
        val ids = transcripts.withWords().first()
        if (ids.isEmpty() || !goOn()) return null
        val inDrive = inDrive()
        status.accountWorks()
        val waiting = ids.filter { id -> contentOf(id)?.let { (_, bytes) -> !inDrive[id].holds(bytes) } ?: false }
        status.update { it.copy(total = it.done + waiting.size) }

        val made = mutableMapOf<String, String>()
        var problem: BackupProblem? = null
        try {
            for (id in waiting) {
                if (!goOn()) break
                // Read again: it may have been corrected while the others were sent.
                val (call, bytes) = contentOf(id) ?: continue
                try {
                    val old = inDrive[id]?.maxByOrNull(RecordingFile::createdAt)
                    val file = RecordingFile.ofTranscript(call, folders.folderFor(call))
                    if (old == null) made[id] = create(file, bytes) else client.replaceContent(old.id, file.mimeType, bytes)
                    status.update { it.copy(done = it.done + 1) }
                } catch (e: DriveException) {
                    if (e.problem != BackupProblem.OTHER) throw e
                    problem = e.problem
                }
            }
        } finally {
            // Together and not one by one, because each change writes the whole store.
            if (made.isNotEmpty()) store.update { it.copy(newTranscripts = it.newTranscripts + made) }
        }
        return problem
    }

    private suspend fun inDrive(): Map<String, List<DriveFile>> {
        val listed = client.list("${DriveClient.hasProperty(RecordingFile.TYPE, RecordingFile.TYPE_TRANSCRIPT)} and trashed=false")
            .filter { it.trashed == false }
            .mapNotNull { file -> RecordingFile.transcriptOf(file)?.let { it to file } }
            .groupBy({ it.first }, { it.second })
        // Files made moments ago may not show up in the search yet, and must not be made twice.
        val unlisted = store.memory.newTranscripts.filterKeys { it !in listed }
            .mapNotNull { (id, fileId) -> client.get(fileId)?.takeIf { it.trashed == false }?.let { id to listOf(it) } }.toMap()
        store.update { it.copy(newTranscripts = unlisted.mapValues { (_, files) -> files.single().id }) }
        return listed + unlisted
    }

    private suspend fun contentOf(id: String): Pair<Recording, ByteArray>? {
        val call = recordings.get(id) ?: return null
        val transcript = transcripts.get(id)?.takeIf { it.turns.isNotEmpty() } ?: return null
        return call to write(call, transcript)
    }

    private suspend fun create(file: NewFile, bytes: ByteArray): String {
        val size = bytes.size.toLong()
        val sent = client.sendBytes(client.startUpload(file, size), { bytes.inputStream() }, 0, size) { }
        return (sent as? UploadStatus.Complete)?.fileId
            ?: throw DriveException(BackupProblem.OTHER, "Drive did not finish the upload", transient = true)
    }

    private fun List<DriveFile>?.holds(bytes: ByteArray): Boolean {
        if (this == null) return false
        val md5 = MessageDigest.getInstance("MD5").digest(bytes).toHex()
        return maxByOrNull(RecordingFile::createdAt)?.md5Checksum == md5
    }
}
