package app.parley

import android.content.Context
import androidx.work.WorkerFactory
import app.parley.core.SettingsRepository
import app.parley.core.UpdateController
import app.parley.update.UpdateModule

/** Parley from its GitHub releases updates itself from there. */
class StoreUpdates(context: Context, settings: SettingsRepository) {
    private val module = UpdateModule(context, settings, repository = "eliau2005/parley")
    val controller: UpdateController = module.controller
    val workerFactory: WorkerFactory? = module.workerFactory
}
