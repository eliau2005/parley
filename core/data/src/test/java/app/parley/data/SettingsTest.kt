package app.parley.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.parley.core.BackupContent
import app.parley.core.CallLength
import app.parley.core.GeminiRule
import app.parley.core.RecordingsFolder
import app.parley.core.Settings
import app.parley.core.ThemeMode
import app.parley.core.TranscribeWhen
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SettingsTest {
    @get:Rule val folder = TemporaryFolder()

    private val store by lazy { PreferenceDataStoreFactory.create { folder.root.resolve("settings.preferences_pb") } }
    private val settings by lazy { DataStoreSettingsRepository(store) }

    @Test fun `defaults, then what was saved`() = runTest {
        assertEquals(Settings(), settings.current())
        val changed = Settings(
            onboardingDone = true, theme = ThemeMode.DARK, dynamicColor = true, backupEnabled = true,
            backupOnMeteredNetwork = true, backupContent = BackupContent.BOTH, transcribeWhen = TranscribeWhen.MANUAL, voiceRecognition = false,
            geminiEnabled = true, geminiRule = GeminiRule(setOf("0521234567", "Dana"), CallLength.AT_MOST, 12), geminiFromDrive = true, geminiModel = "gemini-9-flash", checkForUpdates = false,
            exportFolder = "content://tree/primary%3AParley",
            recordingsFolders = setOf(RecordingsFolder("Music/Calls: mine", "1a2b-3c4d"), RecordingsFolder("Recordings/Call", "external_primary")),
            earlierFolders = setOf(RecordingsFolder.DEFAULT, RecordingsFolder("", "external_primary")),
            callLanguages = setOf("en", "he"),
        )
        settings.update { changed }
        assertEquals(changed, settings.current())
        settings.update { it.copy(geminiModel = null, exportFolder = null, geminiRule = GeminiRule()) }
        assertEquals(changed.copy(geminiModel = null, exportFolder = null, geminiRule = GeminiRule()), settings.current())
    }

    @Test fun `changes at the same time do not undo each other`() = runTest {
        launch { settings.update { it.copy(backupEnabled = true) } }
        launch { settings.update { it.copy(theme = ThemeMode.LIGHT) } }.join()
        testScheduler.advanceUntilIdle()
        settings.update { it.copy(onboardingDone = true) }
        assertEquals(Settings(onboardingDone = true, backupEnabled = true, theme = ThemeMode.LIGHT, callLanguages = setOf("he")), settings.current())
    }

    @Test fun `settings saved before updates existed stay, and checking is on`() = runTest {
        store.edit { it[stringPreferencesKey("theme")] = "DARK" }
        assertEquals(Settings(theme = ThemeMode.DARK, checkForUpdates = true), settings.current())
    }

    @Test fun `a folder read before is remembered until it is chosen again`() {
        val music = RecordingsFolder("Music/Calls", "external_primary")
        val moved = Settings().readingFrom(music, instead = RecordingsFolder.DEFAULT)
        assertEquals(setOf(music) to setOf(RecordingsFolder.DEFAULT), moved.recordingsFolders to moved.earlierFolders)
        assertEquals("the same one again", moved, moved.readingFrom(music, instead = music))
        val both = moved.readingFrom(RecordingsFolder.DEFAULT)
        assertEquals(setOf(music, RecordingsFolder.DEFAULT) to emptySet<RecordingsFolder>(), both.recordingsFolders to both.earlierFolders)
        val back = both.notReadingFrom(music)
        assertEquals(setOf(RecordingsFolder.DEFAULT) to setOf(music), back.recordingsFolders to back.earlierFolders)
        assertEquals("the last one stays", back, back.notReadingFrom(RecordingsFolder.DEFAULT))
    }

    @Test fun `the one folder of an earlier version is still read, and can be added to`() = runTest {
        store.edit { it[stringPreferencesKey("recordings_folder")] = "external_primary:Recordings/Call" }
        val samsung = RecordingsFolder("Recordings/Call", "external_primary")
        assertEquals(setOf(samsung), settings.current().recordingsFolders)
        settings.update { it.readingFrom(RecordingsFolder.DEFAULT) }
        assertEquals(setOf(samsung, RecordingsFolder.DEFAULT), settings.current().recordingsFolders)
    }

    @Test fun `whoever set Parley up before it asked about languages has Hebrew, and nobody else`() = runTest {
        assertEquals("a new user is asked", emptySet<String>(), settings.current().callLanguages)
        store.edit { it[booleanPreferencesKey("onboarding_done")] = true }
        assertEquals(setOf("he"), settings.current().callLanguages)
        settings.update { it.copy(theme = ThemeMode.DARK) }
        assertEquals("any other change keeps it", setOf("he"), settings.current().callLanguages)
        settings.update { it.copy(callLanguages = setOf("en")) }
        assertEquals(setOf("en"), settings.current().callLanguages)
    }

    @Test fun `an unknown value falls back to the default`() = runTest {
        store.edit { it[stringPreferencesKey("theme")] = "SEPIA" }
        assertEquals(ThemeMode.SYSTEM, settings.current().theme)
    }
}
