package app.parley.drive

import android.Manifest
import android.app.PendingIntent
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import app.parley.core.Recording
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

internal data class Fingerprint(val md5: String, val size: Long)

/** Reads recordings on the phone. Nothing here can change one. */
internal interface PhoneAudio {
    /** Throws [LocalReadException]. */
    fun open(uri: String): InputStream
    /** The file's name now, or null when it cannot be told. */
    fun name(uri: String): String?
}

/** MediaStore can give an old address to another file when it rebuilds itself; a recording's id is its file name. */
internal fun PhoneAudio.isStill(r: Recording) = r.localUri?.let(::name) == r.id

/** The recording's own bytes on the phone. Fails when its address now leads to another file. */
internal suspend fun PhoneAudio.fingerprint(r: Recording): Fingerprint = withContext(Dispatchers.IO) {
    if (!isStill(r)) throw LocalReadException(null)
    fingerprint { open(r.localUri!!) }
}

/** MD5 and size of the bytes as they are now. */
internal suspend fun fingerprint(open: () -> InputStream): Fingerprint = withContext(Dispatchers.IO) {
    try {
        open().use { input ->
            val digest = MessageDigest.getInstance("MD5")
            val buffer = ByteArray(64 * 1024)
            var size = 0L
            while (true) {
                ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
                size += n
            }
            Fingerprint(digest.digest().toHex(), size)
        }
    } catch (e: IOException) {
        throw e as? LocalReadException ?: LocalReadException(e)
    }
}

internal fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

/** True only when Drive reported both values and both are equal. */
internal fun DriveFile.holds(local: Fingerprint) = size == local.size && md5Checksum.equals(local.md5, ignoreCase = true)

/** The way to remove recordings from the phone. Given to [DriveSpaceManager] and to nothing else. */
internal interface PhoneRemoval {
    /** Whether Android's delete dialog can take this URI. */
    fun canRequest(uri: String): Boolean
    fun deleteRequest(uris: List<String>): PendingIntent
    /** True only when the file is certainly no longer there. */
    fun isGone(uri: String): Boolean
}

internal class MediaStoreAudio(private val context: Context) : PhoneAudio {
    override fun open(uri: String): InputStream = try {
        context.contentResolver.openInputStream(Uri.parse(uri)) ?: throw LocalReadException(null)
    } catch (e: IOException) {
        throw e as? LocalReadException ?: LocalReadException(e)
    } catch (e: SecurityException) {
        throw LocalReadException(e)
    }

    override fun name(uri: String): String? = try {
        context.contentResolver.query(Uri.parse(uri), arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (_: RuntimeException) {
        null // MediaStore did not answer
    }
}

internal class MediaStoreRemoval(private val context: Context) : PhoneRemoval {
    private val resolver get() = context.contentResolver

    override fun canRequest(uri: String): Boolean {
        val parsed = Uri.parse(uri)
        if (parsed.scheme != ContentResolver.SCHEME_CONTENT || parsed.authority != MediaStore.AUTHORITY) return false
        return try {
            ContentUris.parseId(parsed) >= 0
        } catch (_: NumberFormatException) {
            false
        } catch (_: UnsupportedOperationException) {
            false
        }
    }

    override fun deleteRequest(uris: List<String>): PendingIntent = MediaStore.createDeleteRequest(resolver, uris.map(Uri::parse))

    override fun isGone(uri: String): Boolean {
        // Without the permission MediaStore hides files that are still there, which looks just like a removed one.
        if (context.checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
        val parsed = Uri.parse(uri)
        return try {
            val rows = resolver.query(parsed, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.count }
            rows == 0 && !canOpen(parsed)
        } catch (_: RuntimeException) {
            false // MediaStore did not answer: unknown, so not gone
        }
    }

    private fun canOpen(uri: Uri): Boolean = try {
        resolver.openFileDescriptor(uri, "r")?.close()
        true
    } catch (_: FileNotFoundException) {
        false
    }
}
