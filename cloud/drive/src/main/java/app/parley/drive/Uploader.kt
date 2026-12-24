package app.parley.drive

import app.parley.core.BackupProblem
import app.parley.core.Recording
import app.parley.core.RemoteCopy

/**
 * Puts one recording in Drive exactly once. Safe to repeat at any point: a cut upload continues from its remembered
 * session, a finished one that was never recorded is recognised by that session or by its `parley_id`.
 */
internal class Uploader(
    private val client: DriveClient,
    private val store: DriveStore,
    private val audio: PhoneAudio,
    private val backoff: Backoff = exponentialBackoff,
) {
    suspend fun upload(r: Recording, folders: DriveFolders, onPercent: (Int) -> Unit): RemoteCopy {
        val uri = r.localUri ?: throw LocalReadException(null)
        val local = audio.fingerprint(r)
        if (local.size == 0L) throw LocalReadException(null)

        val present = client.list(RecordingFile.queryFor(r.id))
            .firstOrNull { RecordingFile.recordingId(it) == r.id && it.trashed == false && it.holds(local) }
        val file = present ?: send(r, uri, local, folders, onPercent)

        // Not known to be bad, so it is not trashed; the session stays and the next run asks again.
        if (file.md5Checksum == null || file.size == null)
            throw DriveException(BackupProblem.OTHER, "Drive has not checked the upload yet", transient = true)
        if (!file.holds(local)) {
            forgetSession(r.id)
            // Only a file made just now, and damaged: left in place, each new try would add another.
            client.trash(file.id)
            throw DriveException(BackupProblem.OTHER, "The upload arrived damaged")
        }
        // The recorder may have added to the phone's file meanwhile. What Drive has is sound, but not all of it.
        if (!file.holds(audio.fingerprint(r))) {
            forgetSession(r.id)
            throw DriveException(BackupProblem.OTHER, "The recording changed while it was sent")
        }
        return checkNotNull(RecordingFile.toRemoteCopy(file))
    }

    /** To be called once the catalogue knows about the copy; until then the session is what prevents a second upload. */
    fun forgetSession(id: String) = store.update { it.copy(sessions = it.sessions - id) }

    private suspend fun send(r: Recording, uri: String, local: Fingerprint, folders: DriveFolders, onPercent: (Int) -> Unit): DriveFile {
        resume(r.id, uri, local, onPercent)?.let { return it }
        val session = client.startUpload(RecordingFile.of(r, folders.folderFor(r)), local.size)
        store.update { it.copy(sessions = it.sessions + (r.id to UploadSession(session, local.md5, local.size))) }
        return transfer(r.id, uri, session, local.size, UploadStatus.Incomplete(0), onPercent)
            ?: throw DriveException(BackupProblem.OTHER, "Drive dropped the upload", transient = true)
    }

    private suspend fun resume(id: String, uri: String, local: Fingerprint, onPercent: (Int) -> Unit): DriveFile? {
        val session = store.memory.sessions[id] ?: return null
        if (session.md5 == local.md5 && session.size == local.size) {
            val status = dropSessionOnRefusal(id) { client.uploadStatus(session.uri, session.size) }
            transfer(id, uri, session.uri, session.size, status, onPercent)?.takeIf { it.trashed == false }?.let { return it }
        }
        forgetSession(id)
        return null
    }

    /** Sends until Drive has it all, asking after each cut how much arrived. Null when Drive forgot the session. */
    private suspend fun transfer(
        id: String, uri: String, session: String, size: Long, from: UploadStatus, onPercent: (Int) -> Unit,
    ): DriveFile? = dropSessionOnRefusal(id) {
        var status = from
        var failures = 0
        while (true) {
            val before = status as? UploadStatus.Incomplete ?: break
            status = if (before.received >= size) {
                // Everything arrived but Drive has not finished with it: there is nothing to send, only to ask.
                backoff(failures + 1)
                client.uploadStatus(session, size)
            } else try {
                // 100 is for a copy that has been checked.
                client.sendBytes(session, { audio.open(uri) }, before.received, size) { onPercent((it * 99 / size).toInt()) }
            } catch (e: DriveException) {
                if (!e.transient || failures >= MAX_FAILURES) throw e
                backoff(failures + 1)
                client.uploadStatus(session, size)
            }
            val after = status as? UploadStatus.Incomplete ?: break
            failures = if (after.received > before.received) 0 else failures + 1
            if (failures > MAX_FAILURES) throw DriveException(BackupProblem.OTHER, "The upload does not advance", transient = true)
        }
        (status as? UploadStatus.Complete)?.let { settled(it.fileId) }
    }

    /** Drive may need a moment after an upload to give the checksum. */
    private suspend fun settled(fileId: String): DriveFile? {
        var file = client.get(fileId)
        var asked = 0
        while (file != null && (file.md5Checksum == null || file.size == null) && asked < MAX_FAILURES) {
            backoff(++asked)
            file = client.get(fileId)
        }
        return file
    }

    /** A session Drive objects to would fail in the same way for ever, so the next try starts a new one. */
    private suspend fun <T> dropSessionOnRefusal(id: String, block: suspend () -> T): T = try {
        block()
    } catch (e: DriveException) {
        if (e.problem == BackupProblem.OTHER && !e.transient) forgetSession(id)
        throw e
    }

    private companion object { const val MAX_FAILURES = 3 }
}
