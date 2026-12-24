package app.parley.freeup

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.parley.R
import app.parley.activity.InlineAction
import app.parley.activity.sentence
import app.parley.backup.ConnectState
import app.parley.backup.ConsentLauncher
import app.parley.backup.attemptSentence
import app.parley.core.BackupProblem
import app.parley.core.FreeUpPlan
import app.parley.core.KeepReason
import app.parley.ui.common.Busy
import app.parley.ui.common.ChoiceButtons
import app.parley.ui.common.ContentWidth
import app.parley.ui.common.GroupCell
import app.parley.ui.common.HeroIcon
import app.parley.ui.common.HeroShapes
import app.parley.ui.common.Loading
import app.parley.ui.common.MainButton
import app.parley.ui.common.Message
import app.parley.ui.common.PageScaffold
import app.parley.ui.common.QuietButton
import app.parley.ui.common.RowGroup
import app.parley.ui.common.WaveRing
import app.parley.ui.common.rememberFormats
import app.parley.ui.theme.group

data class FreeUpActions(
    val back: () -> Unit = {},
    val choose: (FileAge) -> Unit = {},
    val check: () -> Unit = {},
    val remove: () -> Unit = {},
    val connect: () -> Unit = {},
)

@Composable
fun FreeUpRoute(viewModel: FreeUpViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val connect by viewModel.connector.state.collectAsStateWithLifecycle()
    ConsentLauncher(viewModel.connector)
    val dialog = rememberLauncherForActivityResult(StartIntentSenderForResult()) {
        viewModel.onDeleteDialogClosed(it.resultCode == Activity.RESULT_OK)
    }
    LaunchedEffect(viewModel) {
        viewModel.deleteRequests.collect { dialog.launch(IntentSenderRequest.Builder(it).build()) }
    }
    FreeUpScreen(state, connect, FreeUpActions(onBack, viewModel::choose, viewModel::check, viewModel::remove, viewModel.connector::connect))
}

@Composable
fun FreeUpScreen(state: FreeUpUiState, connect: ConnectState, actions: FreeUpActions) {
    PageScaffold(
        stringResource(R.string.free_up_title), actions.back,
        bottomBar = { (state.step as? FreeUpStep.Verified)?.plan?.takeIf { it.removable.isNotEmpty() }?.let { RemoveBar(it, actions.remove) } },
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            when (val step = state.step) {
                FreeUpStep.Loading -> Loading()
                FreeUpStep.BackupOff -> Message(
                    Icons.Outlined.CloudUpload, stringResource(R.string.free_up_needs_backup_title),
                    stringResource(R.string.free_up_needs_backup_text),
                ) {
                    MainButton(actions.connect, enabled = !connect.busy) {
                        Text(stringResource(if (connect.busy) R.string.connecting else R.string.turn_on_backup))
                    }
                    connect.problem?.let {
                        Text(stringResource(it.attemptSentence), Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.error)
                    }
                }
                is FreeUpStep.CannotCheck -> Message(
                    Icons.Outlined.CloudOff, stringResource(R.string.cannot_check_title), stringResource(if (step.problem == BackupProblem.NEEDS_SIGN_IN) step.problem.sentence else step.problem.attemptSentence),
                ) {
                    if (step.problem == BackupProblem.NEEDS_SIGN_IN) MainButton(actions.connect) { Text(stringResource(R.string.sign_in)) }
                    else MainButton(actions.check) { Text(stringResource(R.string.try_again)) }
                }
                is FreeUpStep.Done -> Done(step.bytes, actions)
                else -> Choose(state, step, actions)
            }
        }
    }
}

@Composable
private fun Choose(state: FreeUpUiState, step: FreeUpStep, actions: FreeUpActions) = Column(
    Modifier.widthIn(max = ContentWidth).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp),
    Arrangement.spacedBy(20.dp),
) {
    Column(Modifier.padding(horizontal = 4.dp), Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.free_up_text), style = MaterialTheme.typography.bodyLarge)
        Text(stringResource(R.string.choose_age), Modifier.padding(top = 10.dp).semantics { heading() },
            style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.primary)
    }
    ChoiceButtons(FileAge.entries, state.age, actions.choose, enabled = step != FreeUpStep.Removing) { stringResource(it.label) }
    when (step) {
        is FreeUpStep.Checking -> Checking(step)
        is FreeUpStep.Verified -> Result(step, actions.check)
        FreeUpStep.Removing -> Card { Busy(Modifier.align(Alignment.CenterHorizontally), 72.dp) }
        else -> Unit
    }
}

/** Where the answer appears, whatever stage it is at. */
@Composable
private fun Card(content: @Composable ColumnScope.() -> Unit) = Surface(
    Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLargeIncreased, color = MaterialTheme.colorScheme.group,
) { Column(Modifier.padding(24.dp), Arrangement.spacedBy(12.dp), content = content) }

@Composable
private fun Checking(step: FreeUpStep.Checking) = Card {
    if (step.total == 0) Busy(Modifier.align(Alignment.CenterHorizontally), 72.dp)
    else WaveRing(step.checked / step.total.toFloat(), running = true, Modifier.align(Alignment.CenterHorizontally), 96.dp)
    Text(
        if (step.total == 0) stringResource(R.string.checking_start) else stringResource(R.string.checking, step.checked, step.total),
        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, textAlign = TextAlign.Center,
        style = MaterialTheme.typography.titleMedium,
    )
}

@Composable
private fun Result(step: FreeUpStep.Verified, checkAgain: () -> Unit) {
    val plan = step.plan
    Card {
        if (plan.removable.isEmpty()) {
            Text(stringResource(R.string.nothing_to_remove), style = MaterialTheme.typography.headlineSmallEmphasized)
        } else {
            Text(rememberFormats().size(plan.bytes), style = MaterialTheme.typography.displayLargeEmphasized, color = MaterialTheme.colorScheme.primary)
            val count = plan.removable.size
            Text(pluralStringResource(R.plurals.can_be_removed, count, count), style = MaterialTheme.typography.bodyLarge)
        }
        if (step.checked < step.total) Column {
            Text(stringResource(R.string.checked_part, step.checked, step.total), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            InlineAction(stringResource(R.string.check_again), checkAgain)
        }
    }
    val kept = plan.kept.filterValues { it > 0 }
    if (kept.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.staying_on_phone), Modifier.padding(horizontal = 12.dp).semantics { heading() },
            style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.primary)
        RowGroup {
            kept.forEach { (reason, count) ->
                row { GroupCell { Text(pluralStringResource(reason.sentence, count, count), Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) } }
            }
        }
    }
}

/** The shape grows into place once and then rests. It says that something was finished, not that something was won. */
@Composable
private fun Done(bytes: Long, actions: FreeUpActions) {
    val freed = bytes > 0
    val size = remember { Animatable(if (freed) 0.5f else 1f) }
    val spring = MaterialTheme.motionScheme.slowSpatialSpec<Float>()
    LaunchedEffect(Unit) { size.animateTo(1f, spring) }
    Column(
        Modifier.widthIn(max = ContentWidth).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 24.dp),
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        HeroIcon(if (freed) Icons.Filled.Check else Icons.Outlined.PhoneAndroid, HeroShapes.sunny,
            Modifier.graphicsLayer { scaleX = size.value; scaleY = size.value }, 144.dp)
        Text(
            if (freed) stringResource(R.string.freed, rememberFormats().size(bytes)) else stringResource(R.string.freed_nothing),
            Modifier.padding(top = 28.dp).semantics { heading() }, style = MaterialTheme.typography.headlineLargeEmphasized, textAlign = TextAlign.Center,
        )
        Text(stringResource(if (freed) R.string.freed_text else R.string.freed_nothing_text), Modifier.padding(top = 8.dp, bottom = 24.dp),
            style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        MainButton(actions.back) { Text(stringResource(R.string.done)) }
        // One Android dialog takes a limited number of files, so a very large library needs another round.
        QuietButton(actions.check) { Text(stringResource(R.string.look_for_more)) }
    }
}

@Composable
private fun RemoveBar(plan: FreeUpPlan, onRemove: () -> Unit) {
    val size = rememberFormats().size(plan.bytes)
    Box(Modifier.fillMaxWidth().navigationBarsPadding(), contentAlignment = Alignment.Center) {
        Button(onRemove, Modifier.widthIn(max = ContentWidth).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).heightIn(min = 56.dp)) {
            Text(stringResource(R.string.remove_button, size), style = MaterialTheme.typography.titleMediumEmphasized)
        }
    }
}

private val FileAge.label: Int
    get() = when (this) {
        FileAge.ANY -> R.string.age_any
        FileAge.MONTH -> R.string.age_month
        FileAge.THREE_MONTHS -> R.string.age_three_months
    }

private val KeepReason.sentence: Int
    get() = when (this) {
        KeepReason.NOT_BACKED_UP -> R.plurals.keep_not_backed_up
        KeepReason.MISSING_IN_DRIVE -> R.plurals.keep_missing
        KeepReason.CONTENT_DIFFERS -> R.plurals.keep_differs
        KeepReason.TOO_RECENT -> R.plurals.keep_recent
        KeepReason.UNREADABLE -> R.plurals.keep_unreadable
        KeepReason.NOT_CHECKED -> R.plurals.keep_not_checked
    }
