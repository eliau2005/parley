package app.parley.drive

import app.parley.core.BackupProblem
import app.parley.core.TranscriptRepository
import app.parley.drive.TranscriptFiles.InDrive
import app.parley.drive.TranscriptFiles.OnPhone
import app.parley.drive.TranscriptFiles.Winner
import kotlinx.coroutines.flow.first

/**
 * Keeps a file in Drive for each transcript that has words. It compares the whole library with what Drive has, so a
 * correction, a file deleted in Drive and a run cut short are all put right by the next run. It never removes a file, and
 * replaces one only when this phone has seen exactly the version that it replaces.
 */
internal class TranscriptBackup(
    private val transcripts: TranscriptRepository,
    private val files: TranscriptFiles,
    private val client: DriveClient,
    private val status: BackupStatus,
) {
    /** Returns the last problem that concerned a single transcript. One that concerns them all is thrown. */
    suspend fun run(folders: DriveFolders, goOn: suspend () -> Boolean): BackupProblem? {
        val ids = transcripts.withWords().first()
        if (ids.isEmpty() || !goOn()) return null
        val inDrive = files.list()
        status.accountWorks()
        val waiting = ids.filter { id ->
            val phone = files.onPhone(id)
            phone != null && (!files.knows(phone, inDrive[id].orEmpty()) || files.changedSinceKnown(phone))
        }
        status.update { it.copy(total = it.done + waiting.size) }

        var problem: BackupProblem? = null
        try {
            for (id in waiting) {
                if (!goOn()) break
                try {
                    settle(id, inDrive[id].orEmpty(), folders)
                    status.update { it.copy(done = it.done + 1) }
                } catch (e: DriveException) {
                    if (e.problem != BackupProblem.OTHER) throw e
                    problem = e.problem
                }
            }
        } finally {
            files.save()
        }
        return problem
    }

    private suspend fun settle(id: String, found: List<DriveFile>, folders: DriveFolders, triesLeft: Int = 2) {
        // Read again: it may have been corrected while the others were sent.
        val phone = files.onPhone(id) ?: return
        val (file, md5) = when (val drive = files.look(id, phone, found)) {
            // A file that cannot be read stays as it is. Perhaps the user can still make something of it.
            InDrive.Nothing, InDrive.Damaged -> return create(phone, folders)
            // The newer Parley that made it knows better.
            InDrive.TooNew -> return
            is InDrive.Known -> if (files.changedSinceKnown(phone)) drive.file to drive.md5 else return
            is InDrive.Other -> when (files.whoWins(phone, drive)) {
                Winner.PHONE -> drive.file to drive.md5
                Winner.BOTH -> return create(phone, folders)
                Winner.DRIVE -> { files.take(phone, drive, phone.call); return }
                Winner.SAME, Winner.EACH_ITS_OWN -> return files.remember(phone, drive.file.id, drive.md5)
            }
        }
        // Another phone may have changed it since the list was made.
        val now = client.get(file.id)?.takeIf { it.trashed != true }
        when {
            now == null -> create(phone, folders)
            now.md5Checksum == md5 -> {
                client.replaceContent(file.id, RecordingFile.TRANSCRIPT_MIME, phone.bytes)
                files.remember(phone, file.id, phone.md5)
            }
            triesLeft > 0 -> settle(id, listOf(now) + found.filter { it.id != now.id }, folders, triesLeft - 1)
            else -> throw DriveException(BackupProblem.OTHER, "A file in Drive keeps changing", transient = true)
        }
    }

    private suspend fun create(phone: OnPhone, folders: DriveFolders) {
        val file = RecordingFile.ofTranscript(phone.call, folders.folderFor(phone.call))
        val size = phone.bytes.size.toLong()
        val sent = client.sendBytes(client.startUpload(file, size), { phone.bytes.inputStream() }, 0, size) { }
        val fileId = (sent as? UploadStatus.Complete)?.fileId
            ?: throw DriveException(BackupProblem.OTHER, "Drive did not finish the upload", transient = true)
        files.remember(phone, fileId, phone.md5)
    }
}
