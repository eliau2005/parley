package app.parley.data

import android.Manifest.permission.READ_CALL_LOG
import android.Manifest.permission.READ_CONTACTS
import android.Manifest.permission.READ_MEDIA_AUDIO
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.provider.CallLog.Calls
import android.provider.ContactsContract.CommonDataKinds.Phone as ContactPhone
import android.provider.MediaStore
import android.provider.MediaStore.Audio.Media
import android.telephony.TelephonyManager
import app.parley.core.Direction
import app.parley.core.RecordingsFolder

/** Reads MediaStore, the call log and contacts. It never writes. */
internal class AndroidPhone(private val context: Context) : Phone {
    private val resolver = context.contentResolver

    /**
     * Wherever the recorder saves, Android's index has the file, as long as its folder is not hidden. A folder that is
     * not there, or on a card that is out, simply has no files.
     */
    override fun recordings(chosen: RecordingsFolder, earlier: Set<RecordingsFolder>): List<PhoneFile>? {
        val paths = (earlier + chosen).map { it.relativePath }.distinct()
        return recordings(paths) { path, volume ->
            when {
                chosen.holds(path, volume) -> true
                earlier.any { it.holds(path, volume) } -> false
                else -> null
            }
        }
    }

    /** [isChosen] is null for a file in none of the folders: the same path on another volume. */
    private fun recordings(paths: List<String>, isChosen: (path: String, volume: String?) -> Boolean?) = query(
        READ_MEDIA_AUDIO, Media.EXTERNAL_CONTENT_URI,
        arrayOf(Media._ID, Media.DISPLAY_NAME, Media.DURATION, Media.SIZE, Media.DATE_MODIFIED, Media.IS_PENDING,
            Media.VOLUME_NAME, Media.RELATIVE_PATH),
        "${Media.RELATIVE_PATH} IN (${paths.joinToString { "?" }})", paths.toTypedArray(), Media._ID,
    ) { c ->
        PhoneFile(
            name = c.getString(1) ?: return@query null,
            uri = ContentUris.withAppendedId(Media.EXTERNAL_CONTENT_URI, c.getLong(0)).toString(),
            durationMs = c.getLong(2),
            sizeBytes = c.getLong(3),
            modifiedAtMs = c.getLong(4) * 1000,
            isPending = c.getInt(5) != 0,
            onPrimaryVolume = c.getString(6) == MediaStore.VOLUME_EXTERNAL_PRIMARY,
            inChosenFolder = isChosen(c.getString(7), c.getString(6)) ?: return@query null,
        )
    }

    /** As MediaStore writes it: with a slash at the end, and only that for the top of the storage. */
    private val RecordingsFolder.relativePath get() = "$path/"
    private fun RecordingsFolder.holds(path: String, volume: String?) =
        path == relativePath && (this.volume == null || this.volume == volume)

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
