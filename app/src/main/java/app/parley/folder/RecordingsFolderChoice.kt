package app.parley.folder

import android.Manifest.permission.READ_MEDIA_AUDIO
import android.content.ActivityNotFoundException
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import app.parley.R
import app.parley.core.RecordingsFolder
import app.parley.core.ScanResult
import app.parley.onboarding.isGranted
import app.parley.ui.common.ltr
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.launch

/** Android's own provider for the phone's storage and memory cards. */
private const val STORAGE = "com.android.externalstorage.documents"
private const val PRIMARY = "primary"

class FolderActions(val choose: () -> Unit = {}, val useDefault: () -> Unit = {})

/** Choosing the folder calls are read from, and saying what was found there. [readFrom] saves the choice and looks. */
@Composable
fun rememberFolderActions(
    current: RecordingsFolder, snackbar: SnackbarHostState, readFrom: (RecordingsFolder) -> Deferred<ScanResult?>,
): FolderActions {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    fun say(text: Int) { scope.launch { snackbar.showSnackbar(resources.getString(text)) } }
    fun change(folder: RecordingsFolder) {
        val looked = readFrom(folder)
        scope.launch {
            val found = looked.await()?.total
            // Without access every folder looks empty, and the screen already asks for it.
            if (found == null || !context.isGranted(READ_MEDIA_AUDIO)) return@launch
            snackbar.showSnackbar(
                if (found == 0) resources.getString(R.string.folder_nothing_found)
                else resources.getQuantityString(R.plurals.folder_found, found, found),
            )
        }
    }
    val picker = rememberLauncherForActivityResult(OpenDocumentTree()) { tree ->
        if (tree == null) return@rememberLauncherForActivityResult
        val folder = folderOf(tree, MediaStore.getExternalVolumeNames(context))
        if (folder == null) say(R.string.folder_refused) else change(folder)
    }
    return FolderActions(
        choose = {
            try {
                picker.launch(pickerStart(current))
            } catch (_: ActivityNotFoundException) {
                say(R.string.folder_no_picker)
            }
        },
        useDefault = { change(RecordingsFolder.DEFAULT) },
    )
}

/**
 * The folder behind a picked [tree], or null when Android's media index does not cover it: another app's storage, a drive
 * that is not among the [indexed] volumes, or a hidden folder. Only its name is used, so the access the picker gives is
 * not kept.
 */
internal fun folderOf(tree: Uri, indexed: Set<String>): RecordingsFolder? {
    if (tree.authority != STORAGE) return null
    val id = DocumentsContract.getTreeDocumentId(tree)
    val root = id.substringBefore(':')
    val inRoot = id.substringAfter(':', "").trim('/')
    val folder = when (root) {
        PRIMARY -> RecordingsFolder(inRoot, MediaStore.VOLUME_EXTERNAL_PRIMARY)
        // The provider's shortcut to Documents.
        "home" -> RecordingsFolder("Documents/$inRoot".trimEnd('/'), MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else -> RecordingsFolder(inRoot, root.lowercase())
    }
    return when {
        folder.volume !in indexed || folder.path.split('/').any { it.startsWith(".") } -> null
        folder == RecordingsFolder.DEFAULT.copy(volume = MediaStore.VOLUME_EXTERNAL_PRIMARY) -> RecordingsFolder.DEFAULT
        else -> folder
    }
}

/** Opens the picker at the folder in use. A place that is not there is ignored by the picker. */
internal fun pickerStart(folder: RecordingsFolder): Uri {
    val root = folder.volume?.takeIf { it != MediaStore.VOLUME_EXTERNAL_PRIMARY }?.uppercase() ?: PRIMARY
    return DocumentsContract.buildDocumentUri(STORAGE, "$root:${folder.path}")
}

@Composable
fun folderName(folder: RecordingsFolder): String {
    val path = if (folder.path.isEmpty()) stringResource(R.string.folder_top) else ltr(folder.path)
    val onPhone = folder.volume == null || folder.volume == MediaStore.VOLUME_EXTERNAL_PRIMARY
    return if (onPhone) path else stringResource(R.string.folder_on_card, path)
}
