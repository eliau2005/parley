package app.parley.export

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.content.edit
import androidx.core.database.sqlite.transaction

/** Opened only when it is first asked, never on the main thread. */
class StoredLedger(private val context: Context) : ExportLedger {
    private val db by lazy {
        object : SQLiteOpenHelper(context, context.noBackupFilesDir.resolve("export.db").path, null, 1) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL("CREATE TABLE written (recording TEXT PRIMARY KEY, digest TEXT NOT NULL)")
                db.execSQL("CREATE TABLE skipped (recording TEXT PRIMARY KEY, made INTEGER NOT NULL)")
            }
            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
    }

    private val store by lazy { context.getSharedPreferences("export", Context.MODE_PRIVATE) }

    override var problem: ExportProblem?
        get() = ExportProblem.entries.find { it.name == store.getString(PROBLEM, null) }
        set(problem) = store.edit { putString(PROBLEM, problem?.name) }

    override fun written(): Map<String, String> = read("SELECT recording, digest FROM written") { getString(1) }

    override fun setWritten(recordingId: String, digest: String): Unit = writing {
        val row = ContentValues().apply { put("recording", recordingId); put("digest", digest) }
        insertWithOnConflict("written", null, row, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun forgetWritten() = writing { delete("written", null, null) }

    override fun skipped(): Map<String, Long> = read("SELECT recording, made FROM skipped") { getLong(1) }

    override fun restart(skipped: Map<String, Long>) = writing {
        transaction {
            delete("written", null, null)
            delete("skipped", null, null)
            skipped.forEach { (id, made) ->
                insertOrThrow("skipped", null, ContentValues().apply { put("recording", id); put("made", made) })
            }
        }
    }

    /** A full disk is met here as well as in the folder. */
    private fun writing(work: SQLiteDatabase.() -> Unit) = try {
        db.writableDatabase.work()
    } catch (e: SQLiteException) {
        throw ExportException(if (e is SQLiteFullException) ExportProblem.NO_SPACE else ExportProblem.OTHER, e)
    }

    private fun <T> read(query: String, value: Cursor.() -> T): Map<String, T> =
        db.readableDatabase.rawQuery(query, null).use { rows ->
            buildMap { while (rows.moveToNext()) put(rows.getString(0), rows.value()) }
        }

    private companion object { const val PROBLEM = "problem" }
}
