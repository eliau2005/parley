package app.parley.folder

import android.Manifest.permission.READ_MEDIA_AUDIO
import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import app.parley.R
import app.parley.core.RecordingsFolder
import app.parley.core.ScanResult
import app.parley.onboarding.isGranted
import app.parley.ui.common.ltr
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Android's own provider for the phone's storage and memory cards. */
private const val STORAGE = "com.android.externalstorage.documents"
private const val PRIMARY = "primary"

/** [choose] opens the picker, for one more folder or for another one instead of the given one. */
class FolderActions(
    val choose: (instead: RecordingsFolder?) -> Unit = {}, val useDefault: () -> Unit = {}, val remove: (RecordingsFolder) -> Unit = {},
)

private val FolderSaver = listSaver<RecordingsFolder?, String>(
    save = { folder -> if (folder == null) emptyList() else listOf(folder.path, folder.volume.orEmpty()) },
    restore = { (path, volume) -> RecordingsFolder(path, volume.ifEmpty { null }) },
)

/** Choosing the folders calls are read from, and saying what was found there. [readFrom] saves the choice and looks. */
@Composable
fun rememberFolderActions(
    snackbar: SnackbarHostState, readFrom: (RecordingsFolder, instead: RecordingsFolder?) -> Deferred<ScanResult?>,
    stopReading: (RecordingsFolder) -> Unit = {},
): FolderActions {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    fun say(text: Int) { scope.launch { snackbar.showSnackbar(resources.getString(text)) } }
    fun read(folder: RecordingsFolder, instead: RecordingsFolder? = null) {
        val looked = readFrom(folder, instead)
        scope.launch {
            val result = looked.await()
            // Without access every folder looks empty, and the screen already asks for it.
            if (result == null || !context.isGranted(READ_MEDIA_AUDIO)) return@launch
            val hidden = context.hiddenIn(folder)
            // Said also when some calls were found: with one of SKVALEX's two folders hidden, half of them are missing.
            if (hidden.isNotEmpty()) snackbar.showSnackbar(
                resources.getString(R.string.folder_hidden, hidden.joinToString { ltr(it) }),
                withDismissAction = true, duration = SnackbarDuration.Indefinite,
            ) else snackbar.showSnackbar(
                when {
                    result.total > 0 -> resources.getQuantityString(R.plurals.folder_found, result.total, result.total)
                    result.unknown > 0 -> resources.getQuantityString(R.plurals.folder_unknown_names, result.unknown, result.unknown)
                    else -> resources.getString(R.string.folder_nothing_found)
                },
                duration = if (result.total > 0) SnackbarDuration.Short else SnackbarDuration.Long,
            )
        }
    }
    // Kept, because Android may close Parley behind the picker.
    var instead by rememberSaveable(stateSaver = FolderSaver) { mutableStateOf(null) }
    val picker = rememberLauncherForActivityResult(OpenDocumentTree()) { tree ->
        if (tree == null) return@rememberLauncherForActivityResult
        val folder = folderOf(tree, MediaStore.getExternalVolumeNames(context))
        if (folder == null) say(R.string.folder_refused) else read(folder, instead)
    }
    return FolderActions(
        choose = { current ->
            instead = current
            try {
                picker.launch(pickerStart(current ?: RecordingsFolder.DEFAULT))
            } catch (_: ActivityNotFoundException) {
                say(R.string.folder_no_picker)
            }
        },
        useDefault = { read(RecordingsFolder.DEFAULT) },
        remove = { stopReading(it); say(R.string.folder_removed) },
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

/**
 * The folders whose `.nomedia` file keeps recordings of [folder] out of Android's index: itself, those above it and those
 * inside it. SKVALEX puts such files in its folders. Android tells that one is there, though not what other apps' files hold.
 */
private suspend fun Context.hiddenIn(folder: RecordingsFolder): List<String> = withContext(Dispatchers.IO) {
    val volume = folder.volume ?: MediaStore.VOLUME_EXTERNAL_PRIMARY
    val root = getSystemService(StorageManager::class.java).storageVolumes.find { it.mediaStoreVolumeName == volume }?.directory
    if (root == null) emptyList() else hiddenFolders(root, folder.path)
}

/** Deep enough for a folder for each direction with one for each person inside. */
private const val DEPTH = 3

/** Paths from [root]. A folder whose own name hides it, such as SKVALEX's `.Trash`, is meant to be hidden and does not count. */
internal fun hiddenFolders(root: File, path: String): List<String> {
    // The whole storage has many such folders, and they are no business of a call recorder.
    if (path.isEmpty()) return emptyList()
    val chosen = File(root, path)
    val above = generateSequence(chosen.parentFile) { it.parentFile }.takeWhile { it != root }
    val inside = chosen.walkTopDown().maxDepth(DEPTH).onEnter { it == chosen || !it.name.startsWith(".") }.filter { it.isDirectory }
    return (above + inside).filter { File(it, ".nomedia").exists() }.map { it.relativeTo(root).path }.toList()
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

@Composable
fun folderNames(folders: Set<RecordingsFolder>): String = folders.sortedBy { it.path }.map { folderName(it) }.joinToString(" · ")
