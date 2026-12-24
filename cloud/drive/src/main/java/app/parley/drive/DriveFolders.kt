package app.parley.drive

import app.parley.core.Recording
import java.security.MessageDigest

/**
 * The "Parley" folder and one folder in it per contact or number. They are known by a private property, so the user may
 * rename or move them; one put in the trash is left there and a new one is made. Use one instance per run: each folder is
 * looked up once in its life.
 */
internal class DriveFolders(private val client: DriveClient, private val store: DriveStore) {
    private val confirmed = mutableMapOf<String, String>()

    suspend fun folderFor(r: Recording): String {
        val root = ensure(ROOT, "Parley", parent = null)
        return ensure(r.partyKey?.let(::sha256) ?: UNKNOWN, RecordingFile.folderName(r), root)
    }

    private suspend fun ensure(key: String, name: String, parent: String?): String = confirmed.getOrPut(key) {
        // The remembered id first: a folder made moments ago may not show up in a search yet.
        val remembered = store.memory.folders[key]
        val id = remembered?.takeIf { client.get(it)?.trashed == false }
            ?: client.list("${DriveClient.hasProperty(PROPERTY, key)} and trashed=false").minByOrNull(RecordingFile::createdAt)?.id
            ?: client.createFolder(NewFile(name, DriveClient.FOLDER_TYPE, listOfNotNull(parent), appProperties = mapOf(PROPERTY to key)))
        store.update { it.copy(folders = it.folders + (key to id)) }
        id
    }

    companion object {
        const val PROPERTY = "parley_folder"
        const val ROOT = "root"
        private const val UNKNOWN = "unknown"

        // Names can be longer than a property may be, and a hash also keeps numbers out of folder properties.
        private fun sha256(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).toHex()
    }
}
