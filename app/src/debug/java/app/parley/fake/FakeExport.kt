package app.parley.fake

import app.parley.export.ExportException
import app.parley.export.ExportFolder
import app.parley.export.ExportLedger
import app.parley.export.ExportProblem
import app.parley.export.ExportSchedule
import app.parley.export.ExportStorage

/** Folders in memory. Set [failure] to make the next writes fail, or take a folder out of [folders] to delete it. */
class FakeExportStorage : ExportStorage {
    val access = mutableSetOf<String>()
    val folders = mutableMapOf<String, MutableMap<String, String>>()
    /** Every write, in order, by file name. */
    val writes = mutableListOf<String>()
    var failure: (name: String) -> ExportProblem? = { null }

    override fun keepAccess(folder: String) {
        access += folder
        folders.getOrPut(folder) { mutableMapOf() }
    }
    override fun giveUpAccess(folder: String) { access -= folder }
    override fun nameOf(folder: String) = folder.substringAfterLast('/')

    override fun open(folder: String): ExportFolder {
        if (folder !in access) throw ExportException(ExportProblem.NO_ACCESS)
        val files = folders[folder] ?: throw ExportException(ExportProblem.FOLDER_GONE)
        return object : ExportFolder {
            override fun write(name: String, bytes: ByteArray) = put(files, name, bytes)
        }
    }

    override fun write(document: String, bytes: ByteArray) = put(folders.getOrPut("") { mutableMapOf() }, document, bytes)

    private fun put(files: MutableMap<String, String>, name: String, bytes: ByteArray) {
        failure(name)?.let { throw ExportException(it) }
        writes += name
        files[name] = bytes.decodeToString()
    }
}

class FakeExportLedger : ExportLedger {
    private val written = mutableMapOf<String, String>()
    private var skipped = emptyMap<String, Long>()
    override var problem: ExportProblem? = null
    /** The phone has no space left for Parley's own notes. */
    var full = false
    private fun checkSpace() { if (full) throw ExportException(ExportProblem.NO_SPACE) }

    override fun written() = written.toMap()
    override fun setWritten(recordingId: String, digest: String) { checkSpace(); written[recordingId] = digest }
    override fun forgetWritten() { checkSpace(); written.clear() }
    override fun skipped() = skipped
    override fun restart(skipped: Map<String, Long>) {
        checkSpace()
        written.clear()
        this.skipped = skipped
    }
}

/** Runs nothing by itself: a test calls run. */
class FakeExportSchedule : ExportSchedule {
    var asked = 0
    override fun soon() { asked++ }
    override fun now() { asked++ }
    override fun cancel() = Unit
}
