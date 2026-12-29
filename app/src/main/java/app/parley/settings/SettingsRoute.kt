package app.parley.settings

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.parley.R
import app.parley.backup.ConsentLauncher
import app.parley.folder.rememberFolderActions
import app.parley.onboarding.AllPermissions
import app.parley.onboarding.rememberGranted
import app.parley.onboarding.rememberPermissionRequest
import app.parley.updates.UpdateActions
import app.parley.updates.UpdateSteps
import app.parley.updates.UpdateViewModel
import kotlinx.coroutines.launch

@Composable
fun SettingsRoute(
    viewModel: SettingsViewModel, updates: UpdateViewModel,
    onBack: () -> Unit, onFreeUp: () -> Unit, onAbout: () -> Unit, onWords: () -> Unit, onGeminiCalls: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val connect by viewModel.connector.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val noFolder = stringResource(R.string.no_folder_yet)
    ConsentLauncher(viewModel.connector)
    val update by updates.state.collectAsStateWithLifecycle()
    var showNotes by rememberSaveable { mutableStateOf(false) }
    UpdateSteps(updates, update, snackbar, showNotes) { showNotes = false }
    val missing = AllPermissions - rememberGranted()
    val askFor = rememberPermissionRequest(viewModel::permissionsChanged)
    // Null: another folder for what is already on. Kept, because Android may close Parley behind the folder picker.
    var includeExisting by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val noFolderPicker = stringResource(R.string.folder_no_picker)
    val pickFolder = rememberLauncherForActivityResult(PickFolder()) { picked ->
        val folder = picked?.toString() ?: return@rememberLauncherForActivityResult
        includeExisting?.let { viewModel.turnOnExport(folder, it) } ?: viewModel.moveExport(folder)
    }
    fun chooseFolder(existing: Boolean?) {
        includeExisting = existing
        try {
            pickFolder.launch(state.settings.exportFolder)
        } catch (_: ActivityNotFoundException) {
            scope.launch { snackbar.showSnackbar(noFolderPicker) }
        }
    }
    LaunchedEffect(state.geminiDialog) {
        if (state.geminiDialog == GeminiDialog.Connected) {
            viewModel.closeGeminiDialog()
            onGeminiCalls()
        }
    }
    SettingsScreen(
        state, connect, context.appLanguage,
        SettingsActions(
            back = onBack,
            setBackup = viewModel::setBackup, signIn = viewModel.connector::connect, backUpNow = viewModel::backUpNow,
            setMetered = viewModel::setMetered, setBackupContent = viewModel::setBackupContent,
            restore = viewModel::restore,
            openFolder = {
                scope.launch {
                    val opened = viewModel.folderIntent()?.let { runCatching { context.startActivity(it) }.isSuccess } ?: false
                    if (!opened) snackbar.showSnackbar(noFolder)
                }
            },
            disconnect = viewModel::disconnect, freeUp = onFreeUp,
            setTranscribeWhen = viewModel::setTranscribeWhen, downloadModel = viewModel::downloadModel,
            cancelModelDownload = viewModel::cancelModelDownload, deleteModel = viewModel::deleteModel,
            setVoiceRecognition = viewModel::setVoiceRecognition, forgetVoices = viewModel::forgetVoices,
            connectGemini = viewModel::connectGemini, geminiCalls = onGeminiCalls, setGeminiFromDrive = viewModel::setGeminiFromDrive,
            acceptGemini = viewModel::acceptGemini, closeGemini = viewModel::closeGeminiDialog,
            removeGeminiKey = viewModel::removeGeminiKey,
            refreshGeminiModels = viewModel::refreshGeminiModels, setGeminiModel = viewModel::setGeminiModel,
            setTheme = viewModel::setTheme, setDynamicColor = viewModel::setDynamicColor,
            setLanguage = { context.appLanguage = it }, setCallLanguages = viewModel::setCallLanguages, about = onAbout, words = onWords,
            allowPermissions = { askFor(missing) }, folder = rememberFolderActions(state.settings.recordingsFolder, snackbar, viewModel::readFrom),
        ),
        missing, snackbar, update,
        UpdateActions(openNotes = { showNotes = true }, checkNow = updates::checkNow, setAutomatic = updates::setAutomatic),
        ExportActions(::chooseFolder, viewModel::turnOffExport, { chooseFolder(null) }, viewModel::retryExport),
    )
}
