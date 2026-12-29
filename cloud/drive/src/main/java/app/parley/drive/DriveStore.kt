package app.parley.drive

import android.util.AtomicFile
import app.parley.core.BackupProblem
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileNotFoundException

/** A resumable upload Drive is waiting for, and the content it was started with. */
@Serializable
internal data class UploadSession(val uri: String, val md5: String, val size: Long)

/**
 * The version of a transcript's file that this phone last read or wrote, and what the phone would have written at that
 * moment. The two can differ: each phone has its own name for a contact.
 */
@Serializable
internal data class KnownTranscript(val fileId: String, val driveMd5: String, val phoneMd5: String)

@Serializable
internal data class DriveMemory(
    val connected: Boolean = false,
    val accountEmail: String? = null,
    val lastSuccessAtMs: Long? = null,
    /** What stopped the backup and is still unresolved. Never NO_NETWORK, which says nothing about later. */
    val problem: BackupProblem? = null,
    /** Folder key (see [DriveFolders]) -> Drive id. */
    val folders: Map<String, String> = emptyMap(),
    /** Recording id -> its unfinished upload. */
    val sessions: Map<String, UploadSession> = emptyMap(),
    /** Recording id -> the file of its transcript in the Drive of [copiesAccount]. Outlives disconnecting. */
    val transcripts: Map<String, KnownTranscript> = emptyMap(),
    /** Since the account was connected, not everything in Drive has been brought here yet. */
    val restorePending: Boolean = false,
    /** Whose Drive the catalogue's copies are in, except those in [otherCopies]. Outlives disconnecting. */
    val copiesAccount: String? = null,
    /** Copies in the Drives of accounts used before: e-mail -> file ids. The present account cannot see these. */
    val otherCopies: Map<String, Set<String>> = emptyMap(),
    /** The network type the waiting work was scheduled with, or null when nothing is scheduled. */
    val scheduledNetwork: String? = null,
) {
    /** False for a copy in another account's Drive, about which the present account can say nothing. */
    fun canJudge(fileId: String) = otherCopies.values.none { fileId in it }

    fun disconnected() = DriveMemory(copiesAccount = copiesAccount, otherCopies = otherCopies, transcripts = transcripts)

    /** [known] are the file ids of all copies in the catalogue. */
    fun connectedTo(email: String, known: Set<String>): DriveMemory {
        val before = copiesAccount
        if (before == null || before == email) {
            return copy(connected = true, accountEmail = email, copiesAccount = email, restorePending = true)
        }
        // Folders, transcripts and unfinished uploads belong to the account they were made in.
        return DriveMemory(
            connected = true, accountEmail = email, copiesAccount = email, restorePending = true,
            otherCopies = otherCopies - email + (before to known.filterTo(mutableSetOf(), ::canJudge)),
        )
    }
}

/**
 * What this module remembers between runs. A file rather than preferences, so that it can live in `noBackupFilesDir`:
 * a session address lets anyone finish that upload, and "connected" is not true on another phone.
 */
internal class DriveStore(file: File) {
    private val file = AtomicFile(file)

    @Volatile var memory: DriveMemory = read()
        private set

    @Synchronized
    fun update(change: (DriveMemory) -> DriveMemory) {
        val changed = change(memory)
        if (changed == memory) return
        val out = file.startWrite()
        try {
            out.write(Json.encodeToString(DriveMemory.serializer(), changed).toByteArray())
            file.finishWrite(out)
        } catch (e: java.io.IOException) {
            file.failWrite(out)
            throw e
        }
        memory = changed
    }

    // Everything here can be found again in Drive, so an unreadable file only costs a new sign-in.
    private fun read(): DriveMemory = try {
        json.decodeFromString(DriveMemory.serializer(), file.readFully().decodeToString())
    } catch (_: FileNotFoundException) {
        DriveMemory()
    } catch (_: SerializationException) {
        DriveMemory()
    }

    private companion object { val json = Json { ignoreUnknownKeys = true } }
}
