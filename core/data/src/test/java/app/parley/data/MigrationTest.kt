package app.parley.data

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import app.parley.core.AudioLocation
import app.parley.core.Engine
import app.parley.core.LibraryStats
import app.parley.core.Speaker
import app.parley.core.TranscriptStatus
import app.parley.core.Turn
import app.parley.core.WordChange
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Opens a filled database of the first released version the way the app does, through [DataModule]. */
@RunWith(RobolectricTestRunner::class)
class MigrationTest {
    private val released = JSONObject(File("schemas/app.parley.data.LibraryDatabase/1.json").readText()).getJSONObject("database")

    private fun createReleased(fill: SQLiteDatabase.() -> Unit) {
        val file = context().getDatabasePath("library.db").apply { parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            val tables = released.getJSONArray("entities")
            for (i in 0 until tables.length()) {
                val table = tables.getJSONObject(i)
                fun run(sql: String) = db.execSQL(sql.replace("\${TABLE_NAME}", table.getString("tableName")))
                run(table.getString("createSql"))
                table.optJSONArray("indices")?.let { for (j in 0 until it.length()) run(it.getJSONObject(j).getString("createSql")) }
            }
            released.getJSONArray("setupQueries").let { for (i in 0 until it.length()) db.execSQL(it.getString(i)) }
            db.version = 1
            db.fill()
        }
    }

    private fun SQLiteDatabase.row(table: String, vararg values: Pair<String, Any?>) {
        val row = ContentValues().apply { values.forEach { (column, value) -> put(column, value?.toString()) } }
        assertTrue(insertOrThrow(table, null, row) >= 0)
    }

    private fun SQLiteDatabase.call(rowId: Int, status: String, said: String, remoteId: String?, localUri: String?, pinned: Boolean = false) {
        row(
            "recordings", "rowId" to rowId, "id" to "r$rowId", "startedAt" to rowId * 1000, "direction" to "INCOMING",
            "app" to "WHATSAPP", "contactName" to "דנה $rowId", "number" to "052123456$rowId", "partyKey" to "052123456$rowId",
            "contactPinned" to if (pinned) 1 else 0, "foundName" to if (pinned) "Found" else null, "foundNumber" to null,
            "identified" to 1, "durationMs" to 5000, "sizeBytes" to 100 + rowId, "localUri" to localUri, "modifiedAt" to 77,
            "transcriptStatus" to status, "remote_fileId" to remoteId, "remote_md5" to remoteId?.let { "md5" },
            "remote_sizeBytes" to remoteId?.let { 100 + rowId }, "remote_backedUpAt" to remoteId?.let { 5000 },
        )
        row("search", "rowid" to rowId, "who" to SearchText.indexWho("דנה $rowId", "052123456$rowId"), "said" to SearchText.index(said))
    }

    @Test fun `the first schema is the one that was released`() {
        assertEquals("9697d500a363a38019e623e0b172aeb6", released.getString("identityHash"))
    }

    @Test fun `everything survives from version 1`() = runTest {
        val speakers = listOf("ME", "OTHER", "VOICE_1", "VOICE_2", "UNKNOWN")
        createReleased {
            call(1, "DONE", speakers.indices.joinToString(" ") { "הגמל $it" }, remoteId = "drive1", localUri = "content://1")
            call(2, "DONE", "bank", remoteId = "drive2", localUri = null, pinned = true)
            call(3, "NO_SPEECH", "", remoteId = null, localUri = "content://3")
            call(4, "FAILED", "", remoteId = null, localUri = "content://4")
            call(5, "QUEUED", "", remoteId = null, localUri = null)
            row("transcripts", "recordingId" to "r1", "engine" to "ON_DEVICE", "model" to "m1", "createdAt" to 9)
            row("transcripts", "recordingId" to "r2", "engine" to "GEMINI", "model" to "m2", "createdAt" to 10)
            row("transcripts", "recordingId" to "r3", "engine" to "ON_DEVICE", "model" to "m1", "createdAt" to 11)
            speakers.forEachIndexed { i, speaker ->
                row("turns", "recordingId" to "r1", "position" to i, "startMs" to i * 10, "endMs" to i * 10 + 5, "speaker" to speaker, "text" to "הגמל $i")
            }
            row("turns", "recordingId" to "r2", "position" to 0, "startMs" to 0, "endMs" to 5, "speaker" to "ME", "text" to "bank")
        }

        val module = DataModule(context())
        val calls = module.recordings.library().first().map { it.recording }.sortedBy { it.id }
        assertEquals((1..5).map { "r$it" }, calls.map { it.id })
        assertEquals(
            listOf(TranscriptStatus.DONE, TranscriptStatus.DONE, TranscriptStatus.NO_SPEECH, TranscriptStatus.FAILED, TranscriptStatus.QUEUED),
            calls.map { it.transcriptStatus },
        )
        assertEquals(
            listOf(
                AudioLocation.PHONE_AND_CLOUD, AudioLocation.CLOUD_ONLY, AudioLocation.PHONE_ONLY, AudioLocation.PHONE_ONLY,
                AudioLocation.MISSING,
            ),
            calls.map { it.location },
        )
        assertEquals(remote("drive1").copy(md5 = "md5", sizeBytes = 101), calls[0].remote)
        assertEquals("דנה 1" to "0521234561", calls[0].contactName to calls[0].number)
        assertEquals(listOf(false, true, false, false, false), calls.map { it.contactPinned })
        assertEquals(LibraryStats(5, 101L + 103 + 104, 2, 1, 2, 2, 1), module.recordings.stats().first())

        val first = module.transcripts.get("r1")!!
        assertEquals(speakers.indices.map { Turn(it * 10L, it * 10L + 5, Speaker.valueOf(speakers[it]), "הגמל $it") }, first.turns)
        assertEquals("m1" to 9L, first.model to first.createdAt.toEpochMilli())
        assertEquals(false, first.edited)
        assertEquals(Engine.GEMINI, module.transcripts.get("r2")!!.engine)
        assertEquals(0, module.transcripts.get("r3")!!.turns.size)
        assertNull(module.transcripts.get("r4"))

        suspend fun find(query: String) = module.recordings.library(query).first().map { it.recording.id }
        assertEquals(listOf("r1"), find("גמל"))
        assertEquals(listOf("r2"), find("bank"))
        assertEquals(listOf("r3"), find("052-1234563"))
        assertEquals(5, find("דנה").size)

        // And what is new works on what was there.
        assertEquals(5, module.words.applyToExisting(WordChange("גמל", "גב״ל")).places)
        assertEquals(listOf("r1"), find("גב״ל"))
        module.words.learn(WordChange("גמל", "גב״ל"))
        module.recordings.unpinContact("r2")
        assertEquals("Found", module.recordings.get("r2")!!.contactName)
    }
}
