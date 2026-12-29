package app.parley.activity

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.parley.R
import app.parley.backup.ConnectState
import app.parley.backup.ConsentLauncher
import app.parley.backup.attemptSentence
import app.parley.core.BackupProblem
import app.parley.core.BackupState
import app.parley.core.ModelState
import app.parley.core.RestoreState
import app.parley.core.TranscriptionPhase
import app.parley.core.WaitingFor
import app.parley.ui.common.QuietButton
import app.parley.ui.common.WaveBar
import app.parley.ui.common.partyName
import app.parley.ui.common.rememberFormats
import app.parley.ui.common.rememberToday
import app.parley.ui.theme.group
import kotlinx.coroutines.delay

data class ActivityActions(
    val stopTranscribing: () -> Unit = {},
    val transcribeMissing: () -> Unit = {},
    val downloadModel: (allowMetered: Boolean) -> Unit = {},
    val cancelModelDownload: () -> Unit = {},
    val backUpNow: () -> Unit = {},
    val signIn: () -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivitySheet(viewModel: ActivityViewModel, onDismiss: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val connect by viewModel.connector.state.collectAsStateWithLifecycle()
    ConsentLauncher(viewModel.connector)
    ModalBottomSheet(onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainer, sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))) {
        ActivityContent(
            state, connect,
            ActivityActions(
                viewModel::stopTranscribing, viewModel::transcribeMissing, viewModel::downloadModel,
                viewModel::cancelModelDownload, viewModel::backUpNow, viewModel.connector::connect,
            ),
        )
    }
}

@Composable
fun ActivityContent(state: ActivityUiState, connect: ConnectState, actions: ActivityActions) {
    val activity = state.activity
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()
            .padding(horizontal = 16.dp).padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(R.string.activity_title), Modifier.padding(horizontal = 8.dp).padding(bottom = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.headlineSmallEmphasized)
        // Whatever needs the user comes first.
        if (activity.problem != null) BackupSection(state, connect, actions)
        TranscriptionSection(state, actions)
        ModelSection(activity, actions)
        if (activity.problem == null) BackupSection(state, connect, actions)
    }
}

@Composable
private fun TranscriptionSection(state: ActivityUiState, actions: ActivityActions) {
    val activity = state.activity
    val job = activity.batch.current
    Section(stringResource(R.string.section_transcription)) {
        when {
            job != null -> {
                ItemProgress(state.transcribing?.partyName().orEmpty(), phaseText(job.phase), job.percent)
                if (activity.batch.queued > 0) Secondary(
                    pluralStringResource(R.plurals.calls_waiting, activity.batch.queued, activity.batch.queued))
                InlineAction(stringResource(R.string.stop_transcribing), actions.stopTranscribing)
            }
            activity.batch.queued > 0 -> {
                Secondary(pluralStringResource(R.plurals.calls_queued, activity.batch.queued, activity.batch.queued))
                activity.waitingFor?.let { Secondary(stringResource(it.sentence)) }
                if (lastsAWhile(activity.couldStart)) {
                    if (activity.waitingFor == null) Secondary(stringResource(R.string.waiting_android))
                    InlineAction(stringResource(R.string.transcribe_them_now), actions.transcribeMissing)
                }
            }
            activity.waitingForTranscript > 0 -> {
                Secondary(pluralStringResource(
                    R.plurals.calls_without_transcript, activity.waitingForTranscript, activity.waitingForTranscript))
                if (activity.model is ModelState.Ready) InlineAction(stringResource(R.string.transcribe_them_now), actions.transcribeMissing)
            }
            else -> Secondary(stringResource(R.string.all_transcribed))
        }
    }
}

@Composable
private fun ModelSection(activity: ActivityState, actions: ActivityActions) {
    if (activity.model == ModelState.Ready) return
    Section(stringResource(R.string.speech_model)) { ModelStatus(activity, actions.downloadModel, actions.cancelModelDownload) }
}

/** The model's state and the one thing that can be done about it. Used here, in onboarding and in settings. */
@Composable
fun ModelStatus(activity: ActivityState, onDownload: (allowMetered: Boolean) -> Unit, onCancel: () -> Unit) {
    val formats = rememberFormats()
    val size = formats.size(activity.modelBytes)
    when (val model = activity.model) {
        ModelState.Ready -> Secondary(stringResource(R.string.model_ready, size))
        is ModelState.Downloading -> {
            val waiting = activity.modelWaitsForWifi
            ItemProgress(
                stringResource(if (waiting) R.string.model_waiting_wifi else R.string.model_downloading),
                stringResource(R.string.part_of_whole, formats.size(model.bytes), formats.size(model.total)), model.percent,
            )
            if (waiting && activity.network.online) Secondary(stringResource(R.string.model_waiting_metered))
            Row {
                if (waiting && activity.network.online) InlineAction(stringResource(R.string.use_mobile_data), { onDownload(true) })
                InlineAction(stringResource(R.string.cancel_download), onCancel)
            }
        }
        ModelState.Missing, is ModelState.Failed -> {
            Secondary(stringResource((model as? ModelState.Failed)?.sentence ?: R.string.model_missing))
            InlineAction(
                if (model is ModelState.Failed) stringResource(R.string.try_again) else stringResource(R.string.download_model, formats.size(activity.modelBytesMissing)),
                { onDownload(false) },
            )
        }
    }
}

@Composable
private fun BackupSection(state: ActivityUiState, connect: ConnectState, actions: ActivityActions) {
    val activity = state.activity
    val backup = activity.backup
    val formats = rememberFormats()
    val today = rememberToday()
    Section(stringResource(R.string.section_backup)) {
        val problem = activity.problem
        if (problem != null) {
            Text(stringResource(problem.sentence), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
            if (problem == BackupProblem.NEEDS_SIGN_IN)
                InlineAction(stringResource(R.string.sign_in), actions.signIn, enabled = !connect.busy)
        }
        connect.problem?.let {
            Text(stringResource(it.attemptSentence), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
        }
        BackupCount(activity)
        if (activity.restoring) Secondary(restoreText(backup.restore))
        if (backup.running)
            state.uploads.forEach { ItemProgress(it.call.partyName(), formats.dateTime(it.call.startedAt, today), it.percent) }
        else if (activity.backsUpRecordings && problem == null && activity.notBackedUp > 0)
            InlineAction(stringResource(R.string.back_up_now), actions.backUpNow)
    }
}

/** How much of the library is safe in Drive, always out of all of it, and what the rest is waiting for. */
@Composable
fun BackupCount(activity: ActivityState, detailColor: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    val total = activity.backedUp + activity.notBackedUp
    if (total == 0) return Secondary(stringResource(R.string.nothing_to_back_up))
    if (activity.backupEnabled && !activity.backsUpRecordings) return TranscriptsOnly(activity.backup, detailColor)
    Text(stringResource(R.string.backed_up_of, activity.backedUp, total), style = MaterialTheme.typography.titleMediumEmphasized)
    Text(
        when {
            !activity.backupEnabled -> stringResource(R.string.backup_is_off)
            activity.notBackedUp == 0 && !(activity.backup.running && activity.backup.done < activity.backup.total) -> stringResource(R.string.all_backed_up)
            activity.backup.running -> stringResource(R.string.backing_up_now, activity.backup.done, activity.backup.total)
            else -> {
                val waiting = pluralStringResource(R.plurals.waiting_for_backup, activity.notBackedUp, activity.notBackedUp)
                val reason = when {
                    activity.problem != null -> null
                    !activity.network.online -> R.string.backup_waits_internet
                    activity.backupWaitsForWifi -> R.string.backup_waits_wifi
                    else -> null
                }
                if (reason == null) waiting else stringResource(reason, waiting)
            }
        },
        style = MaterialTheme.typography.bodyMedium, color = detailColor,
    )
}

/** What came, or did not come, of looking for what is in Drive and not here. */
@Composable
fun restoreText(restore: RestoreState?): String = when {
    restore == null -> stringResource(R.string.restore_detail)
    restore.running && restore.total == 0 -> stringResource(R.string.restore_looking)
    restore.running -> stringResource(R.string.restoring, restore.done, restore.total)
    !restore.complete -> stringResource(R.string.restore_unfinished)
    else -> buildList {
        if (restore.restored > 0) add(pluralStringResource(R.plurals.restored, restore.restored, restore.restored))
        if (restore.damaged > 0) add(pluralStringResource(R.plurals.restore_damaged, restore.damaged, restore.damaged))
        if (restore.tooNew > 0) add(pluralStringResource(R.plurals.restore_too_new, restore.tooNew, restore.tooNew))
        if (isEmpty()) add(stringResource(R.string.restore_nothing))
    }.joinToString(" ")
}

/** How many calls have their audio in Drive says nothing here. */
@Composable
private fun TranscriptsOnly(backup: BackupState, detailColor: Color) {
    val formats = rememberFormats()
    val today = rememberToday()
    Text(stringResource(R.string.backup_transcripts_only), style = MaterialTheme.typography.titleMediumEmphasized)
    Text(
        when {
            backup.running && backup.total > 0 -> stringResource(R.string.backing_up_now, backup.done, backup.total)
            else -> backup.lastSuccessAt?.let { stringResource(R.string.last_backup, formats.dateTime(it, today)) }
                ?: stringResource(R.string.never_backed_up)
        },
        style = MaterialTheme.typography.bodyMedium, color = detailColor,
    )
}

/** Work takes a moment to start, and between two calls there is a pause. Neither is worth a word or a button. */
@Composable
fun lastsAWhile(now: Boolean): Boolean {
    var lasts by remember(now) { mutableStateOf(false) }
    LaunchedEffect(now) {
        delay(5_000)
        lasts = now
    }
    return lasts
}

val WaitingFor.sentence: Int
    get() = when (this) {
        WaitingFor.MODEL -> R.string.waiting_model
        WaitingFor.NETWORK -> R.string.waiting_network
        WaitingFor.CHARGING -> R.string.waiting_charging
        WaitingFor.GEMINI_QUOTA -> R.string.waiting_quota
        WaitingFor.SIGN_IN -> R.string.waiting_sign_in
        WaitingFor.STORAGE -> R.string.waiting_storage
    }

/** A text button whose label, not its invisible edge, lines up with the text above. */
@Composable
fun InlineAction(label: String, onClick: () -> Unit, enabled: Boolean = true) =
    QuietButton(onClick, Modifier.offset(x = (-12).dp), enabled) { Text(label) }

@Composable
private fun Section(title: String, content: @Composable () -> Unit) = Surface(
    Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.group,
) {
    Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 12.dp), Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmallEmphasized,
            color = MaterialTheme.colorScheme.primary)
        content()
    }
}

@Composable
private fun Secondary(text: String) =
    Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun ItemProgress(title: String, detail: String, percent: Int) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }, Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(R.string.percent, percent), style = MaterialTheme.typography.bodyMedium)
        }
        WaveBar(percent)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The reasons :speech gives; an unknown one gets the general sentence. */
val ModelState.Failed.sentence: Int
    get() = when (detail) {
        "storage" -> R.string.model_failed_storage
        "checksum" -> R.string.model_failed_checksum
        "network" -> R.string.model_failed_network
        else -> R.string.model_failed
    }

@Composable
fun phaseText(phase: TranscriptionPhase): String = stringResource(
    when (phase) {
        TranscriptionPhase.PREPARING -> R.string.phase_preparing
        TranscriptionPhase.LISTENING -> R.string.phase_listening
        TranscriptionPhase.IDENTIFYING -> R.string.phase_identifying
        TranscriptionPhase.ASKING_GEMINI -> R.string.phase_gemini
        TranscriptionPhase.SAVING -> R.string.phase_saving
    },
)
