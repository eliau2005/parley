package app.parley.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.Room
import app.parley.core.RecordingRepository
import app.parley.core.SettingsRepository
import app.parley.core.TranscriptRepository
import app.parley.core.WordRepository
import kotlinx.coroutines.flow.first

private val Context.settingsStore by preferencesDataStore(
    name = "settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

private val HOME_COUNTRY = stringPreferencesKey("home_country")

private class StoredHomeCountry(private val store: DataStore<Preferences>) : HomeCountry {
    override suspend fun get() = store.data.first()[HOME_COUNTRY]
    override suspend fun set(country: String) { store.edit { it[HOME_COUNTRY] = country } }
}

/** The library, transcripts, learned words and settings. Create one for the whole process: two would not see each other's changes. */
class DataModule(context: Context) {
    private val app = context.applicationContext
    private val db = Room.databaseBuilder(app, LibraryDatabase::class.java, "library.db").build()

    private val home = StoredHomeCountry(app.settingsStore)

    val settings: SettingsRepository = DataStoreSettingsRepository(app.settingsStore)
    val recordings: RecordingRepository = RoomRecordingRepository(db.recordings(), Scanner(db, AndroidPhone(app), settings::current, home), home)
    val transcripts: TranscriptRepository = RoomTranscriptRepository(db, home)
    val words: WordRepository = RoomWordRepository(db)
}
