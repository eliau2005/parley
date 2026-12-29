package app.parley.call

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.HeadsetOff
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PersonSearch
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.parley.R
import app.parley.activity.ItemProgress
import app.parley.activity.ModelStatus
import app.parley.activity.lastsAWhile
import app.parley.activity.phaseText
import app.parley.activity.sentence
import app.parley.core.Direction
import app.parley.core.CallLanguages
import app.parley.core.Engine
import app.parley.core.ModelState
import app.parley.core.Recording
import app.parley.core.Speaker
import app.parley.core.TranscriptStatus
import app.parley.core.TranscriptionFailure
import app.parley.core.Turn
import app.parley.core.WaitingFor
import app.parley.library.callAvatarKey
import app.parley.library.label
import app.parley.player.PlayerState
import app.parley.languages.languageName
import app.parley.languages.screenLocale
import app.parley.languages.sortedByName
import app.parley.settings.Choice
import app.parley.settings.ChoiceDialog
import app.parley.ui.common.Avatar
import app.parley.ui.common.BackButton
import app.parley.ui.common.ConfirmDialog
import app.parley.ui.common.ContentWidth
import app.parley.ui.common.Loading
import app.parley.ui.common.MainButton
import app.parley.ui.common.Message
import app.parley.ui.common.QuietButton
import app.parley.ui.common.displayName
import app.parley.ui.common.partyName
import app.parley.ui.common.rememberFormats
import app.parley.ui.common.rememberToday
import app.parley.ui.common.sharedAvatar
import java.time.Instant

data class CallActions(
    val back: () -> Unit = {},
    val playFrom: (Long) -> Unit = {},
    val openSearch: () -> Unit = {},
    val closeSearch: () -> Unit = {},
    val search: (String) -> Unit = {},
    val nextMatch: (Int) -> Unit = {},
    val copyAll: () -> Unit = {},
    val copyLine: (String) -> Unit = {},
    val shareText: () -> Unit = {},
    val shareAudio: () -> Unit = {},
    val saveAsFile: () -> Unit = {},
    val swapSides: () -> Unit = {},
    val chooseContact: () -> Unit = {},
    val unpinContact: () -> Unit = {},
    val transcribe: (Engine) -> Unit = {},
    /** On the phone, as a call that is all in this language. */
    val transcribeIn: (String) -> Unit = {},
    /** For a call that waits in the queue. */
    val transcribeNow: () -> Unit = {},
    val identifyMe: (Speaker) -> Unit = {},
    val correct: (Turn) -> Unit = {},
    val restore: (Turn) -> Unit = {},
    val hintShown: () -> Unit = {},
    val closeHint: () -> Unit = {},
    /** Queues the call and downloads the model it needs. */
    val getModel: () -> Unit = {},
    val downloadModel: (allowMetered: Boolean) -> Unit = {},
    val cancelModelDownload: () -> Unit = {},
)

/** [player] is a function so that the ticking position redraws only the player and the current line. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CallScreen(
    state: CallUiState, player: () -> PlayerState, actions: CallActions, playerActions: PlayerActions,
    draft: LineDraft? = null, editorActions: EditorActions = EditorActions(), showHint: Boolean = false,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
) {
    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            val search = state.search
            if (search != null) SearchBar(search, actions)
            else TopAppBar(
                title = { state.recording?.let { Header(it) } },
                navigationIcon = { BackButton(actions.back) },
                actions = {
                    if (state.transcript != null) IconButton(actions.openSearch) {
                        Icon(Icons.Outlined.Search, stringResource(R.string.search_in_call))
                    }
                    if (state.recording != null) CallMenu(state, state.recording, actions)
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (draft != null) LineEditorPanel(draft, player, editorActions)
            else state.recording?.let { Player(state, it, player, playerActions) }
        },
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = ContentWidth).fillMaxSize()) {
                when {
                    state.loading -> Loading()
                    state.recording == null ->
                        Message(Icons.Outlined.ErrorOutline, stringResource(R.string.call_gone_title), stringResource(R.string.call_gone_text))
                    state.transcript != null -> {
                        if (state.busy) Box(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) { Progress(state, actions) }
                        else state.failure?.let {
                            Text(stringResource(it.keptSentence), Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                        }
                        if (showHint) CorrectingHint(actions)
                        Conversation(state, player, actions, editing = draft?.startMs)
                    }
                    else -> NoTranscript(state, state.recording, actions)
                }
            }
        }
    }
}

/** The one time Parley mentions that lines can be corrected. Part of the page, in nobody's way. */
@Composable
private fun CorrectingHint(actions: CallActions) {
    LaunchedEffect(Unit) { actions.hintShown() }
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.correcting_hint), Modifier.weight(1f).padding(vertical = 12.dp),
                style = MaterialTheme.typography.bodyMedium)
            QuietButton(actions.closeHint) { Text(stringResource(R.string.got_it)) }
        }
    }
}

@Composable
private fun Header(call: Recording) {
    val formats = rememberFormats()
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        // With very large text the width is needed for the words.
        if (LocalDensity.current.fontScale <= 1.3f)
            Avatar(call.contactName, call.partyKey, Modifier.sharedAvatar(callAvatarKey(call.id)), 44.dp)
        Column {
            Text(call.partyName(), Modifier.semantics { heading() }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleLargeEmphasized)
            Text(
                stringResource(
                    when (call.direction) {
                        Direction.INCOMING -> R.string.header_incoming
                        Direction.OUTGOING -> R.string.header_outgoing
                        Direction.UNKNOWN -> R.string.header_unknown
                    },
                    call.app.displayName(), formats.dateTime(call.startedAt, rememberToday()),
                ),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Player(state: CallUiState, call: Recording, player: () -> PlayerState, actions: PlayerActions) {
    val now = player()
    PlayerBar(
        now, state.transcript?.turns.orEmpty(), now.durationMs.takeIf { it > 0 } ?: call.durationMs,
        audioTrouble(state, now), transcriptKept = state.transcript != null,
        location = stringResource(call.location.label(state.activity.backsUpRecordings)), actions,
    )
}

@Composable
private fun NoTranscript(state: CallUiState, call: Recording, actions: CallActions) {
    // The call may already be queued behind the model; the download is then the thing to watch.
    if (state.busy || state.activity.model is ModelState.Downloading) return Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp), Arrangement.Center,
    ) { Progress(state, actions) }
    val transcribeButton: @Composable (label: Int) -> Unit = { label ->
        when {
            state.offline || !state.hasAudio -> Unit
            state.modelReady -> MainButton({ actions.transcribe(Engine.ON_DEVICE) }) { Text(stringResource(label)) }
            else -> MainButton(actions.getModel) {
                Text(stringResource(R.string.get_speech_model, rememberFormats().size(state.activity.modelBytesMissing)))
            }
        }
    }
    when {
        !state.hasAudio ->
            Message(Icons.Outlined.HeadsetOff, stringResource(R.string.no_audio_title), stringResource(R.string.no_audio_text))
        call.transcriptStatus == TranscriptStatus.NO_SPEECH || call.transcriptStatus == TranscriptStatus.DONE ->
            Message(Icons.AutoMirrored.Outlined.VolumeOff, stringResource(R.string.no_speech_title), stringResource(R.string.no_speech_text)) {
                transcribeButton(R.string.try_again)
            }
        call.transcriptStatus == TranscriptStatus.FAILED || state.failure != null -> Message(
            Icons.Outlined.ErrorOutline, stringResource(R.string.failed_title),
            stringResource(state.failure?.sentence ?: R.string.failed_text),
        ) { transcribeButton(R.string.try_again) }
        else -> Message(
            Icons.AutoMirrored.Outlined.Notes, stringResource(R.string.not_transcribed_title),
            stringResource(whyNotTranscribed(state, remember { Instant.now() })),
        ) { transcribeButton(R.string.transcribe_now) }
    }
}

private val TranscriptionFailure.sentence: Int
    get() = when (this) {
        TranscriptionFailure.GEMINI_QUOTA -> R.string.failure_quota
        TranscriptionFailure.GEMINI_KEY -> R.string.failure_key
        TranscriptionFailure.GEMINI_MODEL -> R.string.failure_model
        TranscriptionFailure.GEMINI_OTHER -> R.string.failure_gemini
        TranscriptionFailure.AUDIO -> R.string.failure_audio
        TranscriptionFailure.OTHER -> R.string.failed_text
    }

/** The same, when an earlier transcript is still on screen. */
private val TranscriptionFailure.keptSentence: Int
    get() = when (this) {
        TranscriptionFailure.GEMINI_QUOTA -> R.string.failure_quota_kept
        TranscriptionFailure.GEMINI_KEY -> R.string.failure_key_kept
        TranscriptionFailure.GEMINI_MODEL -> R.string.failure_model_kept
        TranscriptionFailure.GEMINI_OTHER -> R.string.failure_gemini_kept
        TranscriptionFailure.AUDIO, TranscriptionFailure.OTHER -> R.string.failure_kept
    }

@Composable
private fun Progress(state: CallUiState, actions: CallActions) = Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
    val job = state.job
    if (job != null) ItemProgress(stringResource(R.string.transcribing_this), phaseText(job.phase), job.percent)
    else if (state.busy) Column {
        Text(stringResource(R.string.waiting_to_transcribe), style = MaterialTheme.typography.bodyLarge)
        val idle = lastsAWhile(state.activity.couldStart)
        val why = when {
            // The model speaks for itself below.
            state.waitingFor != null -> state.waitingFor.sentence.takeIf { state.waitingFor != WaitingFor.MODEL }
            // What went wrong will be tried again. "Something" would say nothing.
            state.failure != null && state.failure != TranscriptionFailure.OTHER && state.transcript == null -> state.failure.sentence
            idle -> R.string.waiting_android
            else -> null
        }
        if (why != null) Text(stringResource(why), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // A call that already has a transcript may be waiting for the other engine, which this button would not ask for.
        if (idle && state.transcript == null)
            MainButton(actions.transcribeNow, Modifier.padding(top = 16.dp)) { Text(stringResource(R.string.transcribe_now)) }
    }
    if (!state.modelReady) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.speech_model), style = MaterialTheme.typography.titleSmall)
        ModelStatus(state.activity, actions.downloadModel, actions.cancelModelDownload)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchBar(search: CallSearch, actions: CallActions) {
    val focus = remember { FocusRequester() }
    var text by rememberSaveable { mutableStateOf(search.query) }
    // Arriving from a library search, the match is what to look at, not the keyboard.
    LaunchedEffect(Unit) { if (search.query.isEmpty()) focus.requestFocus() }
    TopAppBar(
        navigationIcon = { BackButton(actions.closeSearch) },
        title = {
            TextField(
                text, { text = it; actions.search(it) }, Modifier.fillMaxWidth().focusRequester(focus),
                placeholder = { Text(stringResource(R.string.search_in_call), maxLines = 1) },
                textStyle = MaterialTheme.typography.bodyLarge, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { actions.nextMatch(1) }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                ),
            )
        },
        actions = {
            if (search.query.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                val any = search.matches.isNotEmpty()
                Text(
                    if (any) stringResource(R.string.match_of, search.selected + 1, search.matches.size)
                    else stringResource(R.string.no_matches),
                    style = MaterialTheme.typography.bodyMedium,
                )
                IconButton({ actions.nextMatch(-1) }, enabled = any) {
                    Icon(Icons.Outlined.KeyboardArrowUp, stringResource(R.string.previous_match))
                }
                IconButton({ actions.nextMatch(1) }, enabled = any) {
                    Icon(Icons.Outlined.KeyboardArrowDown, stringResource(R.string.next_match))
                }
            }
        },
    )
}

@Composable
private fun OneLanguageDialog(languages: Set<String>, onSelect: (String) -> Unit, onDismiss: () -> Unit) {
    val locale = screenLocale()
    ChoiceDialog<String?>(
        stringResource(R.string.one_language_title), sortedByName(CallLanguages.of(languages), locale).map { Choice(it.code, languageName(it.code, locale)) },
        selected = null, { it?.let(onSelect) }, onDismiss,
    )
}

@Composable
private fun CallMenu(state: CallUiState, call: Recording, actions: CallActions) {
    var open by remember { mutableStateOf(false) }
    var asking by rememberSaveable { mutableStateOf<Engine?>(null) }
    val edited = state.transcript?.edited == true
    var choosingLanguage by rememberSaveable { mutableStateOf(false) }
    var language by rememberSaveable { mutableStateOf<String?>(null) }
    if (choosingLanguage) OneLanguageDialog(state.activity.callLanguages, { if (edited) language = it else actions.transcribeIn(it) }) { choosingLanguage = false }
    language?.let { code ->
        ConfirmDialog(stringResource(R.string.replace_corrections_title), stringResource(R.string.replace_corrections_text),
            stringResource(R.string.transcribe_again), { actions.transcribeIn(code) }, { language = null })
    }
    // The yes to this dialog is what lets :speech send audio from Drive, for this call only.
    fun fromDrive(engine: Engine) = engine == Engine.GEMINI && call.localUri == null
    fun transcribe(engine: Engine) = if (edited || fromDrive(engine)) asking = engine else actions.transcribe(engine)
    asking?.let { engine ->
        val drive = fromDrive(engine)
        ConfirmDialog(
            stringResource(if (drive) R.string.gemini_drive_call_title else R.string.replace_corrections_title),
            listOfNotNull(
                if (drive) stringResource(R.string.gemini_drive_call_text) else null,
                if (edited) stringResource(R.string.replace_corrections_text) else null,
            ).joinToString("\n\n"),
            stringResource(when {
                drive -> R.string.gemini_drive_call_accept
                engine == Engine.GEMINI -> R.string.improve_with_gemini
                else -> R.string.transcribe_again
            }),
            { actions.transcribe(engine) }, { asking = null },
        )
    }

    @Composable
    fun Item(label: Int, icon: ImageVector, detail: Int? = null, action: () -> Unit) = DropdownMenuItem(
        text = {
            Column {
                Text(stringResource(label))
                detail?.let {
                    Text(stringResource(it), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        onClick = { open = false; action() },
        leadingIcon = { Icon(icon, null) },
        modifier = if (detail == null) Modifier else Modifier.padding(vertical = 4.dp),
    )

    Box {
        IconButton({ open = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.menu)) }
        DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.large) {
            if (state.transcript != null) {
                Item(R.string.copy_transcript, Icons.Outlined.ContentCopy, action = actions.copyAll)
                Item(R.string.share_transcript, Icons.Outlined.Share, action = actions.shareText)
                Item(R.string.save_as_json, Icons.Outlined.DataObject, R.string.save_as_json_detail, actions.saveAsFile)
            }
            if (call.localUri != null) Item(R.string.share_audio, Icons.Outlined.AudioFile, action = actions.shareAudio)
            if (state.transcript?.sidesKnown == true) Item(R.string.swap_sides, Icons.Outlined.SwapHoriz, R.string.swap_sides_detail, actions.swapSides)
            Item(R.string.choose_contact, Icons.Outlined.PersonSearch, action = actions.chooseContact)
            if (call.contactPinned) Item(R.string.unpin_contact, Icons.AutoMirrored.Outlined.Undo, action = actions.unpinContact)
            if (state.transcript != null && state.canTranscribe && state.modelReady)
                Item(R.string.transcribe_again, Icons.Outlined.Refresh) { transcribe(Engine.ON_DEVICE) }
            // With one language there is nothing to have got wrong.
            if (state.transcript != null && state.canTranscribe && state.modelReady && CallLanguages.models(state.activity.callLanguages).size > 1)
                Item(R.string.one_language, Icons.Outlined.Translate, R.string.one_language_detail) { choosingLanguage = true }
            if (state.geminiAvailable && state.canTranscribe)
                Item(R.string.improve_with_gemini, Icons.Outlined.AutoAwesome, R.string.improve_with_gemini_detail) {
                    transcribe(Engine.GEMINI)
                }
        }
    }
}
