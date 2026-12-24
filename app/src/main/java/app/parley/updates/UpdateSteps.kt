package app.parley.updates

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.parley.R
import app.parley.core.InstallStep
import app.parley.ui.common.ConfirmDialog
import kotlinx.coroutines.launch

/**
 * What follows a tap on "Update", on whichever screen it was: Android's own question, or first an explanation of the
 * permission Android wants, or why it did not work. Also shows the sheet with the notes while [sheet] is true.
 */
@Composable
fun UpdateSteps(viewModel: UpdateViewModel, state: UpdateUiState, snackbar: SnackbarHostState, sheet: Boolean, closeSheet: () -> Unit) {
    val scope = rememberCoroutineScope()
    val packages = LocalContext.current.packageManager
    // Nothing to do afterwards: Android has replaced and closed Parley, or nothing has changed.
    val question = rememberLauncherForActivityResult(StartActivityForResult()) {}
    val permission = rememberLauncherForActivityResult(StartActivityForResult()) {
        viewModel.permissionAnswered(packages.canRequestPackageInstalls())
    }
    fun ManagedActivityResultLauncher<Intent, ActivityResult>.open(intent: Intent) =
        try { launch(intent) } catch (_: ActivityNotFoundException) { viewModel.couldNotOpen() }

    val step = state.step
    LaunchedEffect(step) {
        if (step !is InstallStep.Confirm) return@LaunchedEffect
        viewModel.stepTaken()
        closeSheet()
        question.open(step.intent)
    }
    val failure = state.failure?.let { stringResource(it.sentence) }
    LaunchedEffect(failure) {
        if (failure == null) return@LaunchedEffect
        // The message would be hidden behind the sheet.
        closeSheet()
        viewModel.failureSaid()
        scope.launch { snackbar.showSnackbar(failure) }
    }

    if (sheet && state.supported && state.now.update != null) UpdateSheet(state, viewModel::install, viewModel::download, closeSheet)
    if (step is InstallStep.NeedsPermission) ConfirmDialog(
        stringResource(R.string.update_permission_title), stringResource(R.string.update_permission_text),
        stringResource(R.string.update_permission_open), { permission.open(step.intent) }, viewModel::stepTaken,
    )
}
