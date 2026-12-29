package app.parley.update

import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import app.parley.core.InstallStep
import app.parley.core.SettingsRepository
import app.parley.core.UpdateController
import app.parley.core.UpdateProblem
import app.parley.core.UpdateStage
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Duration

internal class GitHubUpdateController(
    private val updater: Updater,
    private val installer: ApkInstaller,
    private val schedule: UpdateSchedule,
    private val settings: SettingsRepository,
) : UpdateController {
    override val state = updater.state
    private val installing = Mutex()

    override suspend fun checkNow() {
        if (!state.value.supported) return
        updater.check()
        if (updater.wantsDownload) schedule.download(NetworkType.UNMETERED, ExistingWorkPolicy.KEEP)
    }

    override suspend fun opened() {
        if (settings.current().checkForUpdates && !updater.checkedWithin(FRESH)) checkNow()
    }

    override fun download(allowMetered: Boolean) {
        if (!state.value.supported || state.value.update == null) return
        schedule.download(if (allowMetered) NetworkType.CONNECTED else NetworkType.UNMETERED, ExistingWorkPolicy.REPLACE)
    }

    override suspend fun install(): InstallStep = installing.withLock {
        if (!state.value.supported || state.value.stage != UpdateStage.READY) return InstallStep.Failed
        installer.permissionScreen()?.let { return InstallStep.NeedsPermission(it) }
        // It may have been withdrawn since. Offline, the checked file is still good.
        if (!updater.checkedWithin(FRESH)) updater.check()
        if (state.value.stage != UpdateStage.READY) return InstallStep.Failed
        updater.report(null)
        val apk = updater.checkedApk() ?: return InstallStep.Failed
        val question = installer.begin(apk) { updater.report(UpdateProblem.INSTALL_FAILED) }
        if (question != null) return InstallStep.Confirm(question)
        updater.report(UpdateProblem.INSTALL_FAILED)
        InstallStep.Failed
    }

    override suspend fun reschedule() {
        if (state.value.supported && settings.current().checkForUpdates) schedule.daily() else schedule.cancel()
    }

    private companion object { val FRESH: Duration = Duration.ofHours(1) }
}
