package app.parley

import android.content.Context
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import app.parley.core.InstallStep
import app.parley.core.SettingsRepository
import app.parley.core.UpdateController
import app.parley.core.UpdateState
import kotlinx.coroutines.flow.MutableStateFlow

/** F-Droid brings the updates, so this build has no code that could: nothing about updates is shown. */
class StoreUpdates(private val context: Context, @Suppress("UNUSED_PARAMETER") settings: SettingsRepository) {
    val controller: UpdateController = object : UpdateController {
        override val state = MutableStateFlow(UpdateState(supported = false))
        override suspend fun checkNow() = Unit
        override suspend fun opened() = Unit
        override fun download(allowMetered: Boolean) = Unit
        override suspend fun install() = InstallStep.Failed
        /** Runs at app start. The names are those of `UpdateSchedule`, left behind when this replaced the GitHub build. */
        override suspend fun reschedule() {
            for (work in listOf("parley-update-check", "parley-update-download")) WorkManager.getInstance(context).cancelUniqueWork(work)
        }
    }
    val workerFactory: WorkerFactory? = null
}
