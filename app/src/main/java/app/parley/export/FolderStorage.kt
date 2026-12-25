package app.parley.export

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.system.ErrnoException
import android.system.OsConstants
import androidx.core.net.toUri
import java.io.FileNotFoundException
import java.io.IOException
import java.io.SyncFailedException

/** Android's folder picker and the files behind it. */
class FolderStorage(context: Context) : ExportStorage {
    private val resolver = context.contentResolver

    override fun keepAccess(folder: String) = try {
        resolver.takePersistableUriPermission(folder.toUri(), ACCESS)
    } catch (_: SecurityException) {
        // The next run finds that there is no access, and says so.
    }

    override fun giveUpAccess(folder: String) = try {
        resolver.releasePersistableUriPermission(folder.toUri(), ACCESS)
    } catch (_: SecurityException) {
        // It was already gone.
    }

    override fun nameOf(folder: String): String? {
        val tree = folder.toUri()
        val id = DocumentsContract.getTreeDocumentId(tree)
        // Android's own storage has the path in the id, which can still be read when the folder is gone.
        if (tree.authority == PHONE_STORAGE) return id.substringAfter(':').ifEmpty { null }
        return try {
            resolver.query(rootOf(tree), arrayOf(Document.COLUMN_DISPLAY_NAME), null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (_: RuntimeException) {
            null
        }
    }

    override fun open(folder: String): ExportFolder {
        val tree = folder.toUri()
        if (resolver.persistedUriPermissions.none { it.uri == tree && it.isReadPermission && it.isWritePermission })
            throw ExportException(ExportProblem.NO_ACCESS)
        return Folder(tree).also { it.checkExists() }
    }

    override fun write(document: String, bytes: ByteArray) = try {
        put(document.toUri(), bytes)
    } catch (e: Exception) {
        throw ExportException(problemOf(e), e)
    }

    private inner class Folder(private val tree: Uri) : ExportFolder {
        private val root = rootOf(tree)
        /** Read once: asking for each file by name would read the whole folder every time. */
        private val files by lazy { list() }

        fun checkExists() {
            val exists = try {
                resolver.query(root, arrayOf(Document.COLUMN_DOCUMENT_ID), null, null)?.use { it.count > 0 } ?: false
            } catch (e: SecurityException) {
                throw ExportException(ExportProblem.NO_ACCESS, e)
            } catch (_: RuntimeException) {
                false
            }
            if (!exists) throw ExportException(ExportProblem.FOLDER_GONE)
        }

        override fun write(name: String, bytes: ByteArray) = try {
            replace(name, bytes)
        } catch (e: Exception) {
            val problem = problemOf(e)
            // The folder may have gone since the run began.
            if (problem == ExportProblem.OTHER) checkExists()
            throw ExportException(problem, e)
        }

        /** Written whole under another name first: a full disk or a stop half-way leaves the earlier file as it was. */
        private fun replace(name: String, bytes: ByteArray) {
            val partName = "$name.part"
            files.remove(partName)?.let(::delete)
            val part = create("application/octet-stream", partName)
            try {
                put(part, bytes)
            } catch (e: Exception) {
                runCatching { delete(part) }
                throw e
            }
            if (canRename(part)) {
                files.remove(name)?.let(::delete)
                files[name] = DocumentsContract.renameDocument(resolver, part, name) ?: part
            } else {
                delete(part)
                put(files.getOrPut(name) { create(TranscriptFile.MIME, name) }, bytes)
            }
        }

        private fun create(type: String, name: String): Uri =
            DocumentsContract.createDocument(resolver, root, type, name) ?: throw IOException("The folder made no file")

        /** Only ever called for the files made here, by their exact names. */
        private fun delete(document: Uri) {
            try {
                DocumentsContract.deleteDocument(resolver, document)
            } catch (_: FileNotFoundException) {
                // Somebody else was faster.
            }
        }

        private fun canRename(document: Uri): Boolean =
            resolver.query(document, arrayOf(Document.COLUMN_FLAGS), null, null)
                ?.use { it.moveToFirst() && it.getInt(0) and Document.FLAG_SUPPORTS_RENAME != 0 } ?: false

        private fun list(): MutableMap<String, Uri> {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val rows = resolver.query(children, arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID), null, null)
                ?: throw IOException("The folder cannot be listed")
            return rows.use {
                val ours = HashMap<String, Uri>()
                while (it.moveToNext()) {
                    val name = it.getString(0) ?: continue
                    if (TranscriptFile.EXTENSION in name) ours[name] = DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(1))
                }
                ours
            }
        }
    }

    private fun rootOf(tree: Uri) = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    private fun put(document: Uri, bytes: ByteArray) {
        val file = resolver.openFileDescriptor(document, "wt") ?: throw IOException("The file did not open")
        ParcelFileDescriptor.AutoCloseOutputStream(file).use {
            it.write(bytes)
            try {
                // Some file systems say only here that they are full.
                file.fileDescriptor.sync()
            } catch (e: SyncFailedException) {
                // A file that another app passes on, to its cloud for example, cannot be synced.
                if (e.errno != OsConstants.EINVAL) throw e
            }
        }
    }

    private companion object {
        const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        const val PHONE_STORAGE = "com.android.externalstorage.documents"
    }
}

private val Throwable.errno: Int?
    get() = generateSequence(this) { it.cause }.filterIsInstance<ErrnoException>().firstOrNull()?.errno

internal fun problemOf(e: Exception): ExportProblem = when {
    e is SecurityException -> ExportProblem.NO_ACCESS
    e.errno == OsConstants.ENOSPC || e.errno == OsConstants.EDQUOT -> ExportProblem.NO_SPACE
    else -> ExportProblem.OTHER
}
