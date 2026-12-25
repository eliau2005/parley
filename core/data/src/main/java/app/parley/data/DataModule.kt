package app.parley.data

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.Room
import app.parley.core.RecordingRepository
import app.parley.core.SettingsRepository
import app.parley.core.TranscriptRepository
import app.parley.core.WordRepository

private val Context.settingsStore by preferencesDataStore(
    name = "settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/** The library, transcripts, learned words and settings. Create one for the whole process: two would not see each other's changes. */
class DataModule(context: Context) {
    private val app = context.applicationContext
    private val db = Room.databaseBuilder(app, LibraryDatabase::class.java, "library.db").build()

    val settings: SettingsRepository = DataStoreSettingsRepository(app.settingsStore)
    val recordings: RecordingRepository = RoomRecordingRepository(db.recordings(), Scanner(db, AndroidPhone(app), settings::current))
    val transcripts: TranscriptRepository = RoomTranscriptRepository(db)
    val words: WordRepository = RoomWordRepository(db)
}
