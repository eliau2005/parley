package app.parley.activity

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.parley.R
import app.parley.core.BackupProblem
import app.parley.core.ModelState
import app.parley.ui.common.HeroIcon
import app.parley.ui.common.HeroShapes
import app.parley.ui.common.WaveBar

/** What is happening now, in one sentence. Absent when nothing is. Opens the Activity sheet, or Google's sign-in when that is needed. */
@Composable
fun StatusLine(state: ActivityState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    AnimatedVisibility(state.worthShowing, modifier) {
        val alert = state.problem != null
        val scheme = MaterialTheme.colorScheme
        val signIn = state.problem == BackupProblem.NEEDS_SIGN_IN
        val largeText = LocalDensity.current.fontScale > 1.3f
        Surface(
            onClick = onClick,
            shape = MaterialTheme.shapes.largeIncreased,
            color = if (alert) scheme.errorContainer else scheme.secondaryContainer,
            contentColor = if (alert) scheme.onErrorContainer else scheme.onSecondaryContainer,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            Column {
                Row(
                    Modifier.heightIn(min = 52.dp).padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HeroIcon(state.icon, HeroShapes.softCookie, size = 36.dp, color = if (alert) scheme.error else scheme.primary,
                        tint = if (alert) scheme.onError else scheme.onPrimary)
                    Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                        Text(statusText(state), style = MaterialTheme.typography.bodyMedium)
                        // Beside the sentence it would leave room for one word a line.
                        if (signIn && largeText) SignIn()
                        // The sentence above already says how much.
                        if (state.working) WaveBar(state.percent, track = scheme.outlineVariant)
                    }
                    if (signIn) { if (!largeText) SignIn() }
                    else Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
private fun SignIn() = Text(stringResource(R.string.sign_in), style = MaterialTheme.typography.labelLargeEmphasized)

private val ActivityState.icon
    get() = when {
        problem != null -> Icons.Outlined.ErrorOutline
        batch.current != null || needsSpace -> Icons.Outlined.GraphicEq
        restoring -> Icons.Outlined.CloudDownload
        backup.running || backupWaits -> Icons.Outlined.CloudUpload
        else -> Icons.Outlined.Download
    }

private val ActivityState.working: Boolean
    get() = problem == null && (batch.current != null || backup.running || restoring || model is ModelState.Downloading && !modelWaitsForWifi)

/** Null when it cannot be said in one number. */
private val ActivityState.percent: Int?
    get() {
        val job = batch.current
        return when {
            // One bar cannot stand for two things; the sentence has both.
            job != null && (backup.running || restoring) -> null
            job != null -> (batch.finished * 100 + job.percent) / batch.total
            restoring -> restorePercent
            backup.running -> backupPercent
            model is ModelState.Downloading -> model.percent
            else -> null
        }
    }

val ModelState.Downloading.percent: Int get() = if (total <= 0) 0 else (bytes * 100 / total).toInt()

@Composable
fun statusText(state: ActivityState): String {
    state.problem?.let { return stringResource(it.sentence) }
    val model = state.model
    val parts = buildList {
        if (state.batch.current != null) add(
            if (state.batch.total == 1) stringResource(R.string.status_transcribing_one)
            else stringResource(R.string.status_transcribing, state.batch.position, state.batch.total),
        )
        // A backup run begins with it, and has nothing to say yet.
        if (state.restoring) add(stringResource(R.string.status_restoring, state.restorePercent))
        else if (state.backup.running) add(stringResource(R.string.status_backing_up, state.backupPercent))
        if (model is ModelState.Downloading) add(
            if (state.modelWaitsForWifi) stringResource(R.string.status_model_waiting)
            else stringResource(R.string.status_model, model.percent),
        )
        if (isEmpty() && state.needsModel) add(stringResource(R.string.status_needs_model))
        if (isEmpty() && state.needsSpace) add(stringResource(R.string.waiting_storage))
        if (isEmpty() && state.backupWaits) add(stringResource(R.string.status_backup_waits))
    }
    return parts.joinToString(". ")
}

val BackupProblem.sentence: Int
    get() = when (this) {
        BackupProblem.NEEDS_SIGN_IN -> R.string.problem_sign_in
        BackupProblem.NO_NETWORK -> R.string.problem_network
        BackupProblem.DRIVE_FULL -> R.string.problem_drive_full
        BackupProblem.NOT_CONFIGURED -> R.string.problem_not_configured
        BackupProblem.OTHER -> R.string.problem_other
    }
