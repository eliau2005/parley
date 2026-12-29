package app.parley.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import app.parley.core.BackupContent
import app.parley.core.CallLength
import app.parley.core.GeminiRule
import app.parley.core.RecordingsFolder
import app.parley.core.Settings
import app.parley.core.SettingsRepository
import app.parley.core.ThemeMode
import app.parley.core.TranscribeWhen
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

private val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
private val THEME = stringPreferencesKey("theme")
private val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
private val BACKUP_ENABLED = booleanPreferencesKey("backup_enabled")
private val BACKUP_ON_METERED = booleanPreferencesKey("backup_on_metered")
private val BACKUP_CONTENT = stringPreferencesKey("backup_content")
private val TRANSCRIBE_WHEN = stringPreferencesKey("transcribe_when")
private val VOICE_RECOGNITION = booleanPreferencesKey("voice_recognition")
private val GEMINI_ENABLED = booleanPreferencesKey("gemini_enabled")
private val GEMINI_PEOPLE = stringSetPreferencesKey("gemini_people")
private val GEMINI_LENGTH = stringPreferencesKey("gemini_length")
private val GEMINI_MINUTES = intPreferencesKey("gemini_minutes")
private val GEMINI_FROM_DRIVE = booleanPreferencesKey("gemini_from_drive")
private val GEMINI_MODEL = stringPreferencesKey("gemini_model")
private val CALL_LANGUAGES = stringSetPreferencesKey("call_languages")
private val CHECK_FOR_UPDATES = booleanPreferencesKey("check_for_updates")
private val EXPORT_FOLDER = stringPreferencesKey("export_folder")
private val RECORDINGS_FOLDERS = stringSetPreferencesKey("recordings_folders")
/** From when there could be only one. */
private val RECORDINGS_FOLDER = stringPreferencesKey("recordings_folder")
private val EARLIER_FOLDERS = stringSetPreferencesKey("earlier_folders")

internal class DataStoreSettingsRepository(private val store: DataStore<Preferences>) : SettingsRepository {
    override val settings: Flow<Settings> = store.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map(::read)
        .distinctUntilChanged()

    override suspend fun current(): Settings = settings.first()

    override suspend fun update(change: (Settings) -> Settings) {
        store.edit { it.write(change(read(it))) }
    }
}

/** Whoever set Parley up before it asked has the one language there was, and its model. */
private val BEFORE_THE_CHOICE = setOf("he")

/** Anything not stored, or stored by a version that knew other values, has its default. */
private fun read(p: Preferences): Settings {
    val default = Settings()
    return Settings(
        onboardingDone = p[ONBOARDING_DONE] ?: default.onboardingDone,
        theme = ThemeMode.entries.find { it.name == p[THEME] } ?: default.theme,
        dynamicColor = p[DYNAMIC_COLOR] ?: default.dynamicColor,
        backupEnabled = p[BACKUP_ENABLED] ?: default.backupEnabled,
        backupOnMeteredNetwork = p[BACKUP_ON_METERED] ?: default.backupOnMeteredNetwork,
        backupContent = BackupContent.entries.find { it.name == p[BACKUP_CONTENT] } ?: default.backupContent,
        transcribeWhen = TranscribeWhen.entries.find { it.name == p[TRANSCRIBE_WHEN] } ?: default.transcribeWhen,
        voiceRecognition = p[VOICE_RECOGNITION] ?: default.voiceRecognition,
        callLanguages = p[CALL_LANGUAGES] ?: if (p[ONBOARDING_DONE] == true) BEFORE_THE_CHOICE else default.callLanguages,
        geminiEnabled = p[GEMINI_ENABLED] ?: default.geminiEnabled,
        geminiRule = GeminiRule(
            people = p[GEMINI_PEOPLE],
            length = CallLength.entries.find { it.name == p[GEMINI_LENGTH] } ?: default.geminiRule.length,
            minutes = p[GEMINI_MINUTES] ?: default.geminiRule.minutes,
        ),
        geminiFromDrive = p[GEMINI_FROM_DRIVE] ?: default.geminiFromDrive,
        geminiModel = p[GEMINI_MODEL],
        checkForUpdates = p[CHECK_FOR_UPDATES] ?: default.checkForUpdates,
        exportFolder = p[EXPORT_FOLDER],
        recordingsFolders = (p[RECORDINGS_FOLDERS]?.ifEmpty { null } ?: p[RECORDINGS_FOLDER]?.let(::setOf))?.map(::folder)?.toSet()
            ?: default.recordingsFolders,
        earlierFolders = p[EARLIER_FOLDERS]?.map(::folder)?.toSet() ?: default.earlierFolders,
    )
}

private fun MutablePreferences.write(s: Settings) {
    this[ONBOARDING_DONE] = s.onboardingDone
    this[THEME] = s.theme.name
    this[DYNAMIC_COLOR] = s.dynamicColor
    this[BACKUP_ENABLED] = s.backupEnabled
    this[BACKUP_ON_METERED] = s.backupOnMeteredNetwork
    this[BACKUP_CONTENT] = s.backupContent.name
    this[TRANSCRIBE_WHEN] = s.transcribeWhen.name
    this[VOICE_RECOGNITION] = s.voiceRecognition
    if (s.callLanguages.isEmpty()) remove(CALL_LANGUAGES) else this[CALL_LANGUAGES] = s.callLanguages
    this[GEMINI_ENABLED] = s.geminiEnabled
    s.geminiRule.people.let { if (it == null) remove(GEMINI_PEOPLE) else this[GEMINI_PEOPLE] = it }
    this[GEMINI_LENGTH] = s.geminiRule.length.name
    this[GEMINI_MINUTES] = s.geminiRule.minutes
    this[GEMINI_FROM_DRIVE] = s.geminiFromDrive
    s.geminiModel.let { if (it == null) remove(GEMINI_MODEL) else this[GEMINI_MODEL] = it }
    this[CHECK_FOR_UPDATES] = s.checkForUpdates
    s.exportFolder?.let { this[EXPORT_FOLDER] = it } ?: remove(EXPORT_FOLDER)
    this[RECORDINGS_FOLDERS] = s.recordingsFolders.map { it.stored() }.toSet()
    remove(RECORDINGS_FOLDER)
    this[EARLIER_FOLDERS] = s.earlierFolders.map { it.stored() }.toSet()
}

/** "volume:path", with nothing before the colon for any volume. A volume's name has no colon; a path may. */
private fun RecordingsFolder.stored() = "${volume.orEmpty()}:$path"
private fun folder(stored: String) =
    RecordingsFolder(stored.substringAfter(':'), stored.substringBefore(':').ifEmpty { null })
