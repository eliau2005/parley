package app.parley

import android.Manifest.permission.READ_MEDIA_AUDIO
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.parley.core.RecordingsFolder
import app.parley.fake.FakeAppGraph
import app.parley.folder.folderOf
import app.parley.folder.pickerStart
import app.parley.folder.hiddenFolders
import app.parley.navigation.LocalAppGraph
import app.parley.settings.SettingsRoute
import app.parley.settings.SettingsViewModel
import app.parley.ui.common.ltr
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
import java.io.File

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

    @Test fun `Settings adds the usual folder, looks there and says what it found, and takes a folder out again`() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(READ_MEDIA_AUDIO)
        val graph = FakeAppGraph(app, MainScope())
        val music = RecordingsFolder("Music/Calls", "external_primary")
        graph.settings.settings.value = graph.settings.settings.value.readingFrom(music, instead = RecordingsFolder.DEFAULT)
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
        assertEquals(setOf(music, RecordingsFolder.DEFAULT), settings.recordingsFolders)
        assertEquals(1, graph.recordings.scans)
        assertEquals(calls, graph.recordings.all.value)
        val found = calls.count { it.localUri != null }
        // Hidden folders are looked for on another thread, which waitForIdle knows nothing of.
        val answer = app.resources.getQuantityString(R.plurals.folder_found, found, found)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(answer).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(back).assertDoesNotExist()

        compose.onNodeWithContentDescription(app.getString(R.string.folder_remove, ltr(music.path))).performScrollTo().performClick()
        compose.waitForIdle()
        val left = graph.settings.settings.value
        assertEquals(setOf(RecordingsFolder.DEFAULT) to setOf(music), left.recordingsFolders to left.earlierFolders)
        compose.onNodeWithContentDescription(app.getString(R.string.folder_remove, ltr(RecordingsFolder.DEFAULT.path))).assertDoesNotExist()
    }

    @Test fun `nomedia files in the folder, above it and inside it hide calls`() {
        val root = java.nio.file.Files.createTempDirectory("storage").toFile()
        fun hide(path: String) = File(root, path).run { mkdirs(); File(this, ".nomedia").createNewFile() }
        try {
            File(root, "Documents/voix/outgoing").mkdirs()
            hide("")
            hide("Documents/voix/.Trash")
            assertEquals("neither the top of the storage nor a folder meant to be hidden", emptyList<String>(), hiddenFolders(root, "Documents/voix"))
            hide("Documents/voix/incoming")
            assertEquals(listOf("Documents/voix/incoming"), hiddenFolders(root, "Documents/voix"))
            assertEquals(emptyList<String>(), hiddenFolders(root, "Documents/voix/outgoing"))
            hide("Documents/voix")
            assertEquals(listOf("Documents/voix", "Documents/voix/incoming"), hiddenFolders(root, "Documents/voix"))
            assertEquals(listOf("Documents/voix"), hiddenFolders(root, "Documents/voix/outgoing"))
            assertEquals("the whole storage", emptyList<String>(), hiddenFolders(root, ""))
        } finally {
            root.deleteRecursively()
        }
    }
}
