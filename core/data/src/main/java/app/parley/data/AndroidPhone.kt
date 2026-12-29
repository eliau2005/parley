package app.parley.data

import android.Manifest.permission.READ_CALL_LOG
import android.Manifest.permission.READ_CONTACTS
import android.Manifest.permission.READ_MEDIA_AUDIO
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.storage.StorageManager
import android.provider.CallLog.Calls
import android.provider.ContactsContract.CommonDataKinds.Phone as ContactPhone
import android.provider.MediaStore
import android.provider.MediaStore.Audio.Media
import android.telephony.TelephonyManager
import app.parley.core.Direction
import app.parley.core.RecordingsFolder
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.coroutines.resume

/** Thousands of new files can take most of it; looking through a folder Android already knows takes a moment. */
private const val REFRESH_MS = 60_000L

/** Reads MediaStore, the call log and contacts. It never writes; at most it asks Android to bring its index up to date. */
internal class AndroidPhone(private val context: Context) : Phone {
    private val resolver = context.contentResolver

    /** SKVALEX's files are in Android's index only after something asks for it. Given a folder, Android goes through all of it. */
    override suspend fun refresh(folder: RecordingsFolder) {
        // Going through the whole storage each time would cost too much.
        if (folder.path.isEmpty() || !granted(READ_MEDIA_AUDIO)) return
        val volume = folder.volume ?: MediaStore.VOLUME_EXTERNAL_PRIMARY
        val root = context.getSystemService(StorageManager::class.java).storageVolumes
            .find { it.mediaStoreVolumeName == volume }?.directory ?: return
        withTimeoutOrNull(REFRESH_MS) {
            suspendCancellableCoroutine { looked ->
                MediaScannerConnection.scanFile(context, arrayOf(File(root, folder.path).path), null) { _, _ ->
                    if (looked.isActive) looked.resume(Unit)
                }
            }
        }
    }

    /**
     * Wherever the recorder saves, Android's index has the file, as long as its folder is not hidden. A folder that is
     * not there, or on a card that is out, simply has no files.
     */
    override fun recordings(chosen: Set<RecordingsFolder>, earlier: Set<RecordingsFolder>): List<PhoneFile>? {
        return recordings((earlier + chosen).map { it.path }.distinct()) { path, volume ->
            chosen.filter { it.holds(path, volume) }.toSet()
                .takeIf { it.isNotEmpty() || earlier.any { folder -> folder.holds(path, volume) } }
        }
    }

    /**
     * What is anywhere under [paths]. [chosenOf] tells which chosen folders a file is in, and is null when it is in no folder at all: the
     * same path on another volume.
     * MediaStore writes a path with a slash at the end, so all paths under `a/b` are from `a/b/` up to `a/b0`, 0 being the
     * character after the slash. Unlike LIKE this needs no escaping and heeds upper and lower case.
     */
    private fun recordings(paths: List<String>, chosenOf: (path: String, volume: String?) -> Set<RecordingsFolder>?) = query(
        READ_MEDIA_AUDIO, Media.EXTERNAL_CONTENT_URI,
        arrayOf(Media._ID, Media.DISPLAY_NAME, Media.DURATION, Media.SIZE, Media.DATE_MODIFIED, Media.IS_PENDING,
            Media.VOLUME_NAME, Media.RELATIVE_PATH),
        if ("" in paths) null else paths.joinToString(" OR ") { "(${Media.RELATIVE_PATH} >= ? AND ${Media.RELATIVE_PATH} < ?)" },
        if ("" in paths) null else paths.flatMap { listOf("$it/", "${it}0") }.toTypedArray(), Media._ID,
    ) { c ->
        val path = c.getString(7) ?: return@query null
        PhoneFile(
            name = c.getString(1) ?: return@query null,
            uri = ContentUris.withAppendedId(Media.EXTERNAL_CONTENT_URI, c.getLong(0)).toString(),
            durationMs = c.getLong(2),
            sizeBytes = c.getLong(3),
            modifiedAtMs = c.getLong(4) * 1000,
            isPending = c.getInt(5) != 0,
            onPrimaryVolume = c.getString(6) == MediaStore.VOLUME_EXTERNAL_PRIMARY,
            chosenFolders = chosenOf(path, c.getString(6)) ?: return@query null,
            folder = path.trimEnd('/'),
        )
    }

    /** Also what is in a folder inside it. The top of the storage holds everything. */
    private fun RecordingsFolder.holds(path: String, volume: String?) =
        (this.path.isEmpty() || path.startsWith("${this.path}/")) && (this.volume == null || this.volume == volume)

    override fun size(uri: String): Long? = runCatching {
        resolver.openFileDescriptor(Uri.parse(uri), "r")?.use { it.statSize }
    }.getOrNull()

    override fun head(uri: String): ByteArray? = runCatching {
        resolver.openInputStream(Uri.parse(uri))?.use { it.readNBytes(OpusTags.HEAD_BYTES) }
    }.getOrNull()

    override fun calls(fromMs: Long, toMs: Long): List<LoggedCall>? = query(
        READ_CALL_LOG, Calls.CONTENT_URI,
        arrayOf(Calls.DATE, Calls.TYPE, Calls.NUMBER, Calls.NUMBER_PRESENTATION, Calls.CACHED_NAME),
        "${Calls.DATE} BETWEEN ? AND ?", arrayOf(fromMs.toString(), toMs.toString()), Calls.DATE,
    ) { c ->
        val direction = when (c.getInt(1)) {
            Calls.INCOMING_TYPE, Calls.ANSWERED_EXTERNALLY_TYPE -> Direction.INCOMING
            Calls.OUTGOING_TYPE -> Direction.OUTGOING
            else -> return@query null
        }
        val withheld = c.getInt(3) != Calls.PRESENTATION_ALLOWED
        LoggedCall(
            atMs = c.getLong(0),
            direction = direction,
            number = if (withheld) null else c.getString(2),
            name = PhoneNumbers.nameOrNull(c.getString(4)),
        )
    }

    override fun contacts(): List<ContactNumber>? = query(
        READ_CONTACTS, ContactPhone.CONTENT_URI,
        arrayOf(ContactPhone.CONTACT_ID, ContactPhone.DISPLAY_NAME, ContactPhone.NUMBER), null, null,
        // A contact's main number first; the id keeps the order, and so the names shown, the same on every scan.
        "${ContactPhone.IS_SUPER_PRIMARY} DESC, ${ContactPhone.IS_PRIMARY} DESC, ${ContactPhone._ID}",
    ) { c ->
        ContactNumber(c.getLong(0), c.getString(1) ?: return@query null, c.getString(2) ?: return@query null)
    }

    /** Needs no permission. */
    override fun simCountry(): String? =
        context.getSystemService(TelephonyManager::class.java)?.simCountryIso?.ifEmpty { null }

    private fun <T : Any> query(
        permission: String, uri: Uri, columns: Array<String>, where: String?, args: Array<String>?, order: String,
        read: (Cursor) -> T?,
    ): List<T>? {
        if (!granted(permission)) return null
        val rows = runCatching {
            resolver.query(uri, columns, where, args, order)?.use { c ->
                buildList { while (c.moveToNext()) read(c)?.let(::add) }
            }
        }.getOrNull()
        // A permission taken away in the middle gives an empty answer, not an error.
        return rows?.takeIf { granted(permission) }
    }

    private fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}
