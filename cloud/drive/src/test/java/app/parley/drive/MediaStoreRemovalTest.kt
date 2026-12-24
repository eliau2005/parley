package app.parley.drive

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.io.FileNotFoundException

@RunWith(RobolectricTestRunner::class)
class MediaStoreRemovalTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val removal = MediaStoreRemoval(app)
    private val uri = "content://media/external/audio/media/7"

    private fun mediaStore(rows: Int?, readable: Boolean, mayRead: Boolean = true) {
        if (mayRead) shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        Media.rows = rows
        Media.readable = readable
        Robolectric.setupContentProvider(Media::class.java, "media")
    }

    @Test fun `gone only when it is neither listed nor readable`() {
        mediaStore(rows = 0, readable = false)
        assertTrue(removal.isGone(uri))
    }

    @Test fun `still listed is not gone`() { mediaStore(rows = 1, readable = false); assertFalse(removal.isGone(uri)) }

    @Test fun `still readable is not gone`() { mediaStore(rows = 0, readable = true); assertFalse(removal.isGone(uri)) }

    @Test fun `no answer is not gone`() { mediaStore(rows = null, readable = false); assertFalse(removal.isGone(uri)) }

    @Test fun `hidden for want of the permission is not gone`() {
        mediaStore(rows = 0, readable = false, mayRead = false)
        assertFalse(removal.isGone(uri))
    }

    @Test fun `the name comes from MediaStore, or is unknown`() {
        mediaStore(rows = 1, readable = true)
        assertEquals("a.ogg", MediaStoreAudio(app).name(uri))
        Media.rows = 0
        assertNull(MediaStoreAudio(app).name(uri))
        Media.rows = null
        assertNull(MediaStoreAudio(app).name(uri))
    }

    @Test fun `only single MediaStore items can be asked for`() {
        assertTrue(removal.canRequest(uri))
        listOf("content://media/external/audio/media", "content://other/1", "file:///sdcard/a.ogg", "", "content://media/")
            .forEach { assertFalse(it, removal.canRequest(it)) }
    }

    class Media : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? =
            rows?.let { n -> MatrixCursor(p!!).apply { repeat(n) { addRow(p.map { if (it == "_id") 7 else "a.ogg" }) } } }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            if (!readable) throw FileNotFoundException()
            return ParcelFileDescriptor.open(File.createTempFile("a", "ogg"), ParcelFileDescriptor.MODE_READ_ONLY)
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
        companion object { var rows: Int? = 0; var readable = false }
    }
}
