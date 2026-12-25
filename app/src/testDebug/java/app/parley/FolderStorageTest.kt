package app.parley

import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import android.system.ErrnoException
import android.system.OsConstants
import app.parley.export.ExportException
import app.parley.export.ExportProblem
import app.parley.export.FolderStorage
import app.parley.export.problemOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/** The real storage code over Android's own document classes, with a provider that keeps its files in a temporary folder. */
@RunWith(RobolectricTestRunner::class)
class FolderStorageTest {
    @get:Rule val disk = TemporaryFolder()

    private val context = RuntimeEnvironment.getApplication()
    private val storage = FolderStorage(context)
    private val tree = DocumentsContract.buildTreeDocumentUri(AUTHORITY, "Exports").toString()
    private val folder get() = File(disk.root, "Exports")
    private val name = "a.ogg.parley.json"
    private lateinit var provider: DiskProvider

    @Before fun setUp() {
        folder.mkdir()
        val info = ProviderInfo().apply {
            authority = AUTHORITY
            exported = true
            grantUriPermissions = true
            readPermission = android.Manifest.permission.MANAGE_DOCUMENTS
            writePermission = android.Manifest.permission.MANAGE_DOCUMENTS
        }
        provider = Robolectric.buildContentProvider(DiskProvider::class.java).create(info).get()
        provider.root = disk.root
        storage.keepAccess(tree)
    }

    private fun write(text: String) = storage.open(tree).write(name, text.toByteArray())
    private fun files() = folder.listFiles()!!.associate { it.name to it.readText() }
    private fun problem(work: () -> Unit) = assertThrows(ExportException::class.java) { work() }.problem

    @Test fun `a file is written, and then replaced and not doubled`() {
        write("one, which is longer")
        write("two")
        assertEquals(mapOf(name to "two"), files())
    }

    @Test fun `other files in the folder are left alone`() {
        File(folder, "a.ogg.json").writeText("theirs")
        File(folder, "a.ogg").writeText("audio")
        write("one")
        assertEquals(mapOf("a.ogg.json" to "theirs", "a.ogg" to "audio", name to "one"), files())
    }

    @Test fun `when writing fails, the earlier file stays whole`() {
        write("one")
        provider.failOpening = true
        assertEquals(ExportProblem.OTHER, problem { write("two") })
        assertEquals(mapOf(name to "one"), files())
        provider.failOpening = false
        File(folder, "$name.part").writeText("tw")
        write("two")
        assertEquals("what a stopped run left is cleaned up", mapOf(name to "two"), files())
    }

    @Test fun `a folder whose app cannot rename is written directly`() {
        provider.canRename = false
        write("one, which is longer")
        write("two")
        assertEquals(mapOf(name to "two"), files())
    }

    @Test fun `a deleted folder and lost access are told apart`() {
        val open = storage.open(tree)
        folder.deleteRecursively()
        assertEquals(ExportProblem.FOLDER_GONE, problem { open.write(name, ByteArray(1)) })
        assertEquals(ExportProblem.FOLDER_GONE, problem { storage.open(tree) })
        storage.giveUpAccess(tree)
        storage.giveUpAccess(tree)
        assertEquals(ExportProblem.NO_ACCESS, problem { storage.open(tree) })
    }

    @Test fun `a full disk is recognised however deep the reason is`() {
        val full = IOException("write failed", ErrnoException("write", OsConstants.ENOSPC))
        assertEquals(ExportProblem.NO_SPACE, problemOf(full))
        assertEquals(ExportProblem.NO_SPACE, problemOf(IOException(full)))
        assertEquals(ExportProblem.OTHER, problemOf(IOException("?")))
        assertEquals(ExportProblem.NO_ACCESS, problemOf(SecurityException()))
    }

    @Test fun `folders are shown by name`() {
        val phone = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:Documents/Parley")
        assertEquals("Documents/Parley", storage.nameOf(phone.toString()))
        assertEquals("Exports", storage.nameOf(tree))
    }

    class DiskProvider : DocumentsProvider() {
        lateinit var root: File
        var canRename = true
        var failOpening = false

        private fun existing(id: String) = File(root, id).also { if (!it.exists()) throw FileNotFoundException(id) }
        private fun rows(files: List<File>) = MatrixCursor(COLUMNS).apply {
            files.forEach { addRow(arrayOf(it.relativeTo(root).path, it.name, if (canRename) Document.FLAG_SUPPORTS_RENAME else 0)) }
        }
        /** Like Android's own storage: a name that is taken gets a number. */
        private fun free(parent: File, name: String) =
            generateSequence(0) { it + 1 }.map { File(parent, if (it == 0) name else "$name ($it)") }.first { !it.exists() }

        override fun onCreate() = true
        override fun queryRoots(projection: Array<out String>?) = MatrixCursor(emptyArray())
        override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor = rows(listOf(existing(documentId))).only(projection)
        override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor =
            rows(existing(parentDocumentId).listFiles()!!.toList()).only(projection)
        override fun isChildDocument(parentDocumentId: String, documentId: String) = documentId.startsWith(parentDocumentId)
        override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
            if (failOpening) throw FileNotFoundException("no")
            return ParcelFileDescriptor.open(existing(documentId), ParcelFileDescriptor.parseMode(mode))
        }
        override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String =
            free(existing(parentDocumentId), displayName).apply { createNewFile() }.relativeTo(root).path
        override fun deleteDocument(documentId: String) { existing(documentId).delete() }
        override fun renameDocument(documentId: String, displayName: String): String {
            val file = existing(documentId)
            return free(file.parentFile!!, displayName).also { file.renameTo(it) }.relativeTo(root).path
        }

        private fun MatrixCursor.only(projection: Array<out String>?): Cursor {
            val wanted = projection ?: return this
            return MatrixCursor(wanted).also { out -> while (moveToNext()) out.addRow(wanted.map { getString(getColumnIndexOrThrow(it)) }) }
        }
    }

    private companion object {
        const val AUTHORITY = "app.parley.test.documents"
        val COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_FLAGS)
    }
}
