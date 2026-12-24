package app.parley.backup

import android.app.Activity
import android.content.Intent
import android.content.IntentSender
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import app.parley.AppGraph
import app.parley.R
import app.parley.activity.sentence
import app.parley.core.BackupProblem
import app.parley.core.ConnectStep
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

data class ConnectState(val busy: Boolean = false, val problem: BackupProblem? = null)

/**
 * Turning backup on: Google's own screens, then the setting, then the first run. Shared by every screen that offers it.
 * It works in the app's scope, so that leaving the screen cannot leave backup half turned on.
 */
class BackupConnector(private val graph: AppGraph) {
    private val _state = MutableStateFlow(ConnectState())
    val state = _state.asStateFlow()

    private val _consent = Channel<IntentSender>(Channel.BUFFERED)
    val consent = _consent.receiveAsFlow()

    fun connect() {
        if (_state.value.busy) return
        _state.value = ConnectState(busy = true)
        graph.appScope.launch { handle(graph.backup.connect()) }
    }

    /** Works after process death too: the result alone is enough to finish. */
    fun onConsentResult(granted: Boolean, data: Intent?) {
        if (!granted) {
            _state.value = ConnectState()
            return
        }
        _state.value = ConnectState(busy = true)
        graph.appScope.launch { handle(graph.backup.finishConnect(data)) }
    }

    private suspend fun handle(step: ConnectStep) {
        when (step) {
            ConnectStep.Connected -> {
                graph.settings.update { it.copy(backupEnabled = true) }
                graph.backup.reschedule()
                graph.backup.backUpNow()
                _state.value = ConnectState()
                graph.newCalls.startReadingDrive()
            }
            is ConnectStep.NeedsConsent -> _consent.send(step.intentSender)
            is ConnectStep.Failed -> _state.value = ConnectState(problem = step.problem)
        }
    }
}

/** For something the user just tried. Unlike the background sentences, these promise no retry: there is none. */
val BackupProblem.attemptSentence: Int
    get() = when (this) {
        BackupProblem.NEEDS_SIGN_IN -> R.string.attempt_not_granted
        BackupProblem.NO_NETWORK -> R.string.attempt_offline
        BackupProblem.OTHER -> R.string.attempt_other
        BackupProblem.DRIVE_FULL, BackupProblem.NOT_CONFIGURED -> sentence
    }

/** Shows Google's consent screen when [connector] asks for it. */
@Composable
fun ConsentLauncher(connector: BackupConnector) {
    val launcher = rememberLauncherForActivityResult(StartIntentSenderForResult()) {
        connector.onConsentResult(it.resultCode == Activity.RESULT_OK, it.data)
    }
    LaunchedEffect(connector) {
        connector.consent.collect { launcher.launch(IntentSenderRequest.Builder(it).build()) }
    }
}
