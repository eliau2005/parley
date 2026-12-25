package app.parley.speech

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File

/**
 * Requests, attempts and voices. It lives in noBackupFilesDir: voiceprints must never leave the phone. That also means that
 * there is no other copy of them, so an upgrade must carry everything over.
 */
internal class SpeechDb(context: Context, file: File) : SQLiteOpenHelper(context, file.path, null, 5) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE requests (seq INTEGER PRIMARY KEY AUTOINCREMENT, recording TEXT NOT NULL UNIQUE, " +
                "engine TEXT, priority INTEGER NOT NULL, before TEXT NOT NULL, edits TEXT, from_drive INTEGER NOT NULL DEFAULT 0, language TEXT)",
        )
        db.execSQL("CREATE TABLE attempts (recording TEXT PRIMARY KEY, count INTEGER NOT NULL)")
        db.execSQL(CANCELLED)
        db.execSQL(VOICES)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) toVersion2(db)
        if (oldVersion < 3) db.execSQL("ALTER TABLE requests ADD COLUMN edits TEXT")
        // Whoever asked before this version was not asked about audio from Drive.
        if (oldVersion < 4) db.execSQL("ALTER TABLE requests ADD COLUMN from_drive INTEGER NOT NULL DEFAULT 0")
        if (oldVersion < 5) db.execSQL("ALTER TABLE requests ADD COLUMN language TEXT")
    }

    private fun toVersion2(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE requests ADD COLUMN before TEXT NOT NULL DEFAULT 'NONE'")
        db.execSQL(CANCELLED)
        db.execSQL("ALTER TABLE voices RENAME TO voices_1")
        db.execSQL(VOICES)
        db.execSQL(
            "INSERT INTO voices SELECT seq, recording, separate, first, second, turns IS NULL, learned, confirmed, confirmed, " +
                "confirmed, 0 FROM voices_1",
        )
        db.execSQL("DROP TABLE voices_1")
    }

    private companion object {
        const val CANCELLED = "CREATE TABLE cancelled (at INTEGER NOT NULL)"
        const val VOICES = "CREATE TABLE voices (seq INTEGER PRIMARY KEY AUTOINCREMENT, recording TEXT NOT NULL UNIQUE, " +
            "separate INTEGER NOT NULL, first BLOB, second BLOB, named INTEGER NOT NULL, learned INTEGER NOT NULL, " +
            "confirmed INTEGER NOT NULL, swapped INTEGER NOT NULL, learned_before INTEGER NOT NULL, " +
            "confirmed_before INTEGER NOT NULL)"
    }
}

internal fun <T> Cursor.list(read: (Cursor) -> T): List<T> = use { buildList { while (moveToNext()) add(read(this@list)) } }
