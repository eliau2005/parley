package app.parley.background

import app.parley.R
import app.parley.core.BackupController
import app.parley.core.BackupProblem
import app.parley.core.SettingsRepository
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** Asks for the one thing backup cannot do by itself: Google wants the user to sign in again. */
class SignInReminder(private val attention: Attention) {
    suspend fun watch(backup: BackupController, settings: SettingsRepository) {
        combine(backup.state, settings.settings) { state, choices ->
            choices.backupEnabled && state.problem == BackupProblem.NEEDS_SIGN_IN
        }.distinctUntilChanged().collect { needed ->
            if (needed) attention.show(Attention.SIGN_IN, R.string.notify_sign_in_title, R.string.notify_sign_in_text)
            else attention.cancel(Attention.SIGN_IN)
        }
    }
}
