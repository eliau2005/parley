package app.parley.call

import android.content.ActivityNotFoundException
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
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
import app.parley.export.ExportProblem
import app.parley.export.TranscriptFile
import app.parley.ui.common.ConfirmDialog
import app.parley.ui.common.displayName
import app.parley.ui.common.partyName
import app.parley.ui.common.rememberFormats
import app.parley.ui.common.rememberToday
import kotlinx.coroutines.launch

/** Connects [CallScreen] to its view model and to the rest of Android: sharing, the clipboard, the contact picker. */
@Composable
fun CallRoute(viewModel: CallViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val player = viewModel.player.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val formats = rememberFormats()
    val recording = state.recording
    val title = recording?.partyName().orEmpty()
    val names = speakerNames(title)
    val header = recording?.let {
        stringResource(R.string.shared_header, title, it.app.displayName(), formats.dateTime(it.startedAt, rememberToday()))
    }.orEmpty()
    fun wholeText() = transcriptAsText(header, state.transcript?.turns.orEmpty(), names)

    val pickContact = rememberLauncherForActivityResult(PickPhoneNumber()) { picked ->
        picked?.let(context::readPhoneNumber)?.let { (name, number) -> viewModel.pinContact(name, number) }
    }
    val scope = rememberCoroutineScope()
    val noFileApp = stringResource(R.string.no_app_for_files)
    val nameFile = rememberLauncherForActivityResult(CreateDocument(TranscriptFile.MIME)) { named ->
        named?.let { viewModel.saveAsFile(it.toString()) }
    }
    val editing = viewModel.editing
    val edit by editing.state.collectAsStateWithLifecycle()
    val hint by viewModel.hint.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    ShowNotice(edit, snackbar, editing)
    val saved by viewModel.savedFile.collectAsStateWithLifecycle()
    ShowSaved(saved, snackbar, viewModel::savedFileShown)

    BackHandler(enabled = state.search != null, onBack = viewModel::closeSearch)
    var askToDiscard by rememberSaveable { mutableStateOf(false) }
    // Cancel means it; Back is also pressed just to put the keyboard away.
    BackHandler(enabled = edit.draft != null) { if (edit.draft?.changed == true) askToDiscard = true else editing.cancel() }
    if (askToDiscard) ConfirmDialog(
        stringResource(R.string.discard_title), stringResource(R.string.discard_text), stringResource(R.string.discard),
        editing::cancel, { askToDiscard = false },
    )
    if (edit.lessons.isNotEmpty())
        LearnSheet(edit.lessons, LearnActions(editing::always, editing::onlyHere, editing::fixExisting, editing::closeLessons))

    CallScreen(
        state, { player.value },
        CallActions(
            back = onBack,
            playFrom = { viewModel.play(title, it) },
            openSearch = viewModel::openSearch, closeSearch = viewModel::closeSearch,
            search = viewModel::search, nextMatch = viewModel::nextMatch,
            copyAll = { context.copyText(wholeText()) }, copyLine = context::copyText,
            shareText = { context.shareText(wholeText()) },
            shareAudio = { recording?.localUri?.let(context::shareAudio) },
            saveAsFile = {
                try {
                    recording?.let { nameFile.launch(TranscriptFile.nameOf(it.id)) }
                } catch (_: ActivityNotFoundException) {
                    scope.launch { snackbar.showSnackbar(noFileApp) }
                }
            },
            swapSides = viewModel::swapSides,
            chooseContact = {
                try {
                    pickContact.launch(Unit)
                } catch (_: ActivityNotFoundException) {
                    // A phone without a contacts app has nobody to choose.
                }
            },
            unpinContact = viewModel::unpinContact, transcribe = viewModel::transcribe, transcribeIn = viewModel::transcribeIn, transcribeNow = viewModel::transcribeNow,
            identifyMe = viewModel::identifyMe, getModel = viewModel::getModelAndTranscribe,
            correct = { viewModel.closeHint(); editing.begin(it) }, restore = editing::restoreOriginal,
            hintShown = viewModel::hintShown, closeHint = viewModel::closeHint,
            downloadModel = viewModel::downloadModel, cancelModelDownload = viewModel::cancelModelDownload,
        ),
        PlayerActions({ viewModel.playPause(title) }, { viewModel.seek(title, it) }, viewModel::setSpeed),
        edit.draft,
        EditorActions(
            editing::type, { viewModel.pause(); editing.save() }, { viewModel.pause(); editing.cancel() },
            edit.draft?.takeIf { state.hasAudio && !state.offline }?.let { { viewModel.play(title, it.startMs, it.endMs) } },
            viewModel::pause, context::copyText,
        ),
        // One thing at a time: the tip waits for a call that has nothing else to say.
        showHint = hint && edit.draft == null && !state.busy && state.failure == null && state.search == null &&
            state.transcript?.asksWhoIsMe == false,
        snackbar,
    )
}

@Composable
private fun ShowSaved(saved: SavedFile?, snackbar: SnackbarHostState, shown: () -> Unit) {
    if (saved == null) return
    val text = stringResource(when (saved.problem) {
        null -> R.string.file_saved
        ExportProblem.NO_SPACE -> R.string.file_not_saved_no_space
        else -> R.string.file_not_saved
    })
    LaunchedEffect(saved) {
        snackbar.showSnackbar(text, duration = SnackbarDuration.Long)
        shown()
    }
}

/** After the questions, not under them: a sheet covers the snackbar. */
@Composable
private fun ShowNotice(edit: EditUiState, snackbar: SnackbarHostState, editing: LineEditing) {
    val notice = edit.notice?.takeIf { edit.lessons.isEmpty() } ?: return
    val text = stringResource(when (notice.kind) {
        Notice.Kind.SAVED -> R.string.line_corrected
        Notice.Kind.SAVED_AND_LEARNED -> R.string.line_corrected_and_learned
        Notice.Kind.RESTORED -> R.string.line_restored
        Notice.Kind.LINE_CHANGED -> R.string.line_changed
    })
    val undo = stringResource(R.string.undo).takeIf { notice.undo != null }
    LaunchedEffect(notice) {
        val result = snackbar.showSnackbar(text, undo, duration = SnackbarDuration.Long)
        if (result == SnackbarResult.ActionPerformed) editing.undo() else editing.noticeShown()
    }
}
