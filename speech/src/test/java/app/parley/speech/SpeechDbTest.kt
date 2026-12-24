package app.parley.speech

import android.database.sqlite.SQLiteDatabase
import app.parley.core.Engine
import app.parley.core.TranscriptStatus
import app.parley.speech.voice.VoiceBook
import app.parley.speech.voice.pack
import app.parley.speech.work.Priority
import app.parley.speech.work.RequestQueue
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

/** The voices in this database exist nowhere else, so every version on a phone must open with all of them. */
@RunWith(RobolectricTestRunner::class)
class SpeechDbTest {
    @get:Rule val folder = TemporaryFolder()
    private val file by lazy { File(folder.root, "speech.db") }
    private val me = floatArrayOf(1f, 0f)
    private val them = floatArrayOf(0f, 1f)

    /** Written out as they were shipped: the code of today must not decide what an old database looks like. */
    private fun old(version: Int, vararg sql: String, fill: (SQLiteDatabase) -> Unit) = SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
        sql.forEach(db::execSQL)
        fill(db)
        db.version = version
    }

    @Test fun version2KeepsEverything() {
        old(
            2,
            "CREATE TABLE requests (seq INTEGER PRIMARY KEY AUTOINCREMENT, recording TEXT NOT NULL UNIQUE, engine TEXT, priority INTEGER NOT NULL, before TEXT NOT NULL)",
            "CREATE TABLE attempts (recording TEXT PRIMARY KEY, count INTEGER NOT NULL)",
            "CREATE TABLE cancelled (at INTEGER NOT NULL)",
            "CREATE TABLE voices (seq INTEGER PRIMARY KEY AUTOINCREMENT, recording TEXT NOT NULL UNIQUE, separate INTEGER NOT NULL, " +
                "first BLOB, second BLOB, named INTEGER NOT NULL, learned INTEGER NOT NULL, confirmed INTEGER NOT NULL, " +
                "swapped INTEGER NOT NULL, learned_before INTEGER NOT NULL, confirmed_before INTEGER NOT NULL)",
        ) {
            it.execSQL("INSERT INTO voices VALUES (7, 'a', 1, ?, ?, 1, 1, 1, 1, 0, 0)", arrayOf(pack(listOf(me)), pack(listOf(them))))
            it.execSQL("INSERT INTO requests VALUES (3, 'b', 'GEMINI', 0, 'DONE')")
            it.execSQL("INSERT INTO attempts VALUES ('b', 2)")
            it.execSQL("INSERT INTO cancelled VALUES (12345)")
        }
        SpeechDb(RuntimeEnvironment.getApplication(), file).use { db ->
            val book = VoiceBook(db, FakeLibrary(recording("a")))
            assertArrayEquals(me, book.owner()!!, 1e-6f)
            assertArrayEquals(them, book.get("a")!!.second!!, 0f)
            assertTrue(book.get("a")!!.run { separate && named && learned && confirmed && swapped && !learnedBefore })
            val queue = RequestQueue(db)
            val request = queue.all().single()
            assertEquals(listOf("b", Engine.GEMINI, Priority.BY_HAND, TranscriptStatus.DONE), request.run { listOf(recordingId, engine, priority, before) })
            assertNull(queue.replaceableEdits("b"))
            assertFalse(request.fromDrive)
            assertEquals(2, queue.attempts("b"))
            assertEquals(12345L, queue.cancelledAt!!.toEpochMilli())
            queue.add("c", null, Priority.BY_HAND, TranscriptStatus.DONE, edits = "x")
            assertEquals("x", queue.replaceableEdits("c"))
        }
    }

    @Test fun version3KeepsEverything() {
        old(
            3,
            "CREATE TABLE requests (seq INTEGER PRIMARY KEY AUTOINCREMENT, recording TEXT NOT NULL UNIQUE, engine TEXT, priority INTEGER NOT NULL, " +
                "before TEXT NOT NULL, edits TEXT)",
            "CREATE TABLE attempts (recording TEXT PRIMARY KEY, count INTEGER NOT NULL)",
            "CREATE TABLE cancelled (at INTEGER NOT NULL)",
            "CREATE TABLE voices (seq INTEGER PRIMARY KEY AUTOINCREMENT, recording TEXT NOT NULL UNIQUE, separate INTEGER NOT NULL, " +
                "first BLOB, second BLOB, named INTEGER NOT NULL, learned INTEGER NOT NULL, confirmed INTEGER NOT NULL, " +
                "swapped INTEGER NOT NULL, learned_before INTEGER NOT NULL, confirmed_before INTEGER NOT NULL)",
        ) {
            it.execSQL("INSERT INTO voices VALUES (7, 'a', 1, ?, ?, 1, 1, 0, 0, 0, 0)", arrayOf(pack(listOf(me)), pack(listOf(them))))
            it.execSQL("INSERT INTO requests VALUES (3, 'b', 'GEMINI', 0, 'DONE', 'x')")
        }
        SpeechDb(RuntimeEnvironment.getApplication(), file).use { db ->
            assertArrayEquals(me, VoiceBook(db, FakeLibrary()).owner()!!, 1e-6f)
            val queue = RequestQueue(db)
            assertFalse(queue.all().single().fromDrive)
            assertEquals("x", queue.replaceableEdits("b"))
        }
    }

    @Test fun version1KeepsItsVoices() {
        old(
            1,
            "CREATE TABLE requests (seq INTEGER PRIMARY KEY AUTOINCREMENT, recording TEXT NOT NULL UNIQUE, engine TEXT, priority INTEGER NOT NULL)",
            "CREATE TABLE attempts (recording TEXT PRIMARY KEY, count INTEGER NOT NULL)",
            "CREATE TABLE voices (seq INTEGER PRIMARY KEY AUTOINCREMENT, recording TEXT NOT NULL UNIQUE, party TEXT, separate INTEGER NOT NULL, " +
                "first BLOB, second BLOB, learned INTEGER NOT NULL, confirmed INTEGER NOT NULL, turns BLOB)",
            "CREATE INDEX voices_party ON voices(party)",
        ) {
            val voices = arrayOf(pack(listOf(me)), pack(listOf(them)))
            it.execSQL("INSERT INTO voices VALUES (1, 'a', '050', 1, ?, ?, 1, 0, NULL)", voices)
            it.execSQL("INSERT INTO voices VALUES (2, 'b', '050', 0, ?, ?, 0, 0, x'0001')", voices)
            it.execSQL("INSERT INTO requests VALUES (1, 'c', NULL, 1)")
        }
        SpeechDb(RuntimeEnvironment.getApplication(), file).use { db ->
            val book = VoiceBook(db, FakeLibrary())
            assertArrayEquals(me, book.owner()!!, 1e-6f)
            assertFalse(book.get("b")!!.named)
            assertEquals(TranscriptStatus.NONE, RequestQueue(db).all().single().before)
        }
    }
}
