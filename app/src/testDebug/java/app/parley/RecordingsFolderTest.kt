package app.parley

import android.Manifest.permission.READ_MEDIA_AUDIO
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.parley.core.RecordingsFolder
import app.parley.fake.FakeAppGraph
import app.parley.folder.folderOf
import app.parley.folder.pickerStart
import app.parley.navigation.LocalAppGraph
import app.parley.settings.SettingsRoute
import app.parley.settings.SettingsViewModel
import app.parley.ui.theme.ParleyTheme
import app.parley.updates.UpdateViewModel
import kotlinx.coroutines.MainScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class RecordingsFolderTest {
    @get:Rule val compose = createComposeRule()

    private val indexed = setOf("external_primary", "1a2b-3c4d")

    private fun picked(id: String, authority: String = "com.android.externalstorage.documents"): Uri =
        DocumentsContract.buildTreeDocumentUri(authority, id)

    @Test fun `a picked folder is known by its path and storage`() {
        mapOf(
            "primary:Music/Calls" to RecordingsFolder("Music/Calls", "external_primary"),
            "primary:הקלטות" to RecordingsFolder("הקלטות", "external_primary"),
            "1A2B-3C4D:JemRec" to RecordingsFolder("JemRec", "1a2b-3c4d"),
            "1A2B-3C4D:" to RecordingsFolder("", "1a2b-3c4d"),
            "home:Calls" to RecordingsFolder("Documents/Calls", "external_primary"),
            "home:" to RecordingsFolder("Documents", "external_primary"),
            "primary:Recordings/JemRec" to RecordingsFolder.DEFAULT,
            "1A2B-3C4D:Recordings/JemRec" to RecordingsFolder("Recordings/JemRec", "1a2b-3c4d"),
        ).forEach { (id, folder) -> assertEquals(id, folder, folderOf(picked(id), indexed)) }
    }

    @Test fun `a folder that Android's index does not cover is refused`() {
        assertNull("a cloud drive", folderOf(picked("primary:Calls", "com.example.cloud.documents"), indexed))
        assertNull("hidden", folderOf(picked("primary:Music/.calls"), indexed))
        assertNull("inside a hidden one", folderOf(picked("primary:.private/calls"), indexed))
        assertNull("a drive that is not indexed", folderOf(picked("9999-0000:Calls"), indexed))
    }

    @Test fun `the picker opens where the calls are`() {
        fun start(folder: RecordingsFolder) = DocumentsContract.getDocumentId(pickerStart(folder))
        assertEquals("primary:Recordings/JemRec", start(RecordingsFolder.DEFAULT))
        assertEquals("primary:Music", start(RecordingsFolder("Music", "external_primary")))
        assertEquals("1A2B-3C4D:Calls", start(RecordingsFolder("Calls", "1a2b-3c4d")))
    }

    @Test fun `Settings leads back to the usual folder, looks there and says what it found`() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(READ_MEDIA_AUDIO)
        val graph = FakeAppGraph(app, MainScope())
        val music = RecordingsFolder("Music/Calls", "external_primary")
        graph.settings.settings.value = graph.settings.settings.value.readingFrom(music)
        val calls = graph.recordings.all.value
        val viewModel = SettingsViewModel(graph)
        val updates = UpdateViewModel(graph)
        compose.setContent {
            ParleyTheme { CompositionLocalProvider(LocalAppGraph provides graph) { SettingsRoute(viewModel, updates, {}, {}, {}, {}) } }
        }
        val back = app.getString(R.string.folder_default)
        compose.waitUntil(5_000) { !viewModel.state.value.loading }
        compose.onNodeWithText(back).performScrollTo().performClick()
        compose.waitForIdle()

        val settings = graph.settings.settings.value
        assertEquals(RecordingsFolder.DEFAULT to setOf(music), settings.recordingsFolder to settings.earlierFolders)
        assertEquals(1, graph.recordings.scans)
        assertEquals(calls, graph.recordings.all.value)
        val found = calls.count { it.localUri != null }
        compose.onNodeWithText(app.resources.getQuantityString(R.plurals.folder_found, found, found)).assertExists()
        compose.onNodeWithText(back).assertDoesNotExist()
    }

    @Test fun `a nomedia file in the folder or above it hides the calls`() {
        val root = java.nio.file.Files.createTempDirectory("storage").toFile()
        try {
            val calls = java.io.File(root, "Documents/voix").apply { mkdirs() }
            java.io.File(root, ".nomedia").createNewFile()
            assertEquals("the top of the storage is not hidden by it", false, app.parley.folder.hasNoMedia(root, "Documents/voix"))
            java.io.File(calls, ".nomedia").createNewFile()
            assertEquals(true, app.parley.folder.hasNoMedia(root, "Documents/voix"))
            assertEquals(true, app.parley.folder.hasNoMedia(root, "Documents/voix/incoming"))
            assertEquals(false, app.parley.folder.hasNoMedia(root, "Documents"))
        } finally {
            root.deleteRecursively()
        }
    }
}
