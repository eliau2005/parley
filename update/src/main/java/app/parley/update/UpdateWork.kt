package app.parley.update

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import app.parley.core.SettingsRepository
import java.io.IOException
import java.time.Duration

internal class UpdateSchedule(private val context: Context) {
    // Looked up at each use: the app may configure WorkManager only after this object exists.
    private val workManager get() = WorkManager.getInstance(context)

    fun daily() {
        workManager.enqueueUniquePeriodicWork(
            CHECK, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<CheckWorker>(Duration.ofDays(1)).setConstraints(on(NetworkType.CONNECTED)).build(),
        )
    }

    /** Asking again with another network rule replaces the wait; the download goes on where it was. */
    fun download(network: NetworkType, policy: ExistingWorkPolicy) {
        val work = OneTimeWorkRequestBuilder<DownloadWorker>().setConstraints(on(network))
        if (network == NetworkType.UNMETERED) work.addTag(AUTOMATIC)
        workManager.enqueueUniqueWork(DOWNLOAD, policy, work.build())
    }

    /** A download that was asked for by hand goes on: this also runs at every app start while the daily check is off. */
    fun cancel() {
        workManager.cancelUniqueWork(CHECK)
        workManager.cancelAllWorkByTag(AUTOMATIC)
    }

    private fun on(network: NetworkType) = Constraints.Builder().setRequiredNetworkType(network).build()

    companion object {
        const val CHECK = "parley-update-check"
        const val DOWNLOAD = "parley-update-download"
        private const val AUTOMATIC = "parley-update-automatic"
    }
}

internal class CheckWorker(
    context: Context, params: WorkerParameters,
    private val updater: Updater, private val settings: SettingsRepository, private val schedule: UpdateSchedule,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!updater.state.value.supported || !settings.current().checkForUpdates) return Result.success()
        if (!updater.checkedWithin(ALMOST_A_DAY)) updater.check()
        if (updater.wantsDownload) schedule.download(NetworkType.UNMETERED, ExistingWorkPolicy.KEEP)
        // A failed check is not repeated soon: tomorrow is early enough.
        return Result.success()
    }

    private companion object { val ALMOST_A_DAY: Duration = Duration.ofHours(20) }
}

internal class DownloadWorker(context: Context, params: WorkerParameters, private val updater: Updater) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        updater.download()
        Result.success()
    } catch (_: IOException) {
        // After a few tries the daily check takes over.
        if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.success()
    }

    private companion object { const val MAX_RETRIES = 5 }
}

internal class UpdateWorkerFactory(
    private val updater: Updater, private val settings: SettingsRepository, private val schedule: UpdateSchedule,
) : WorkerFactory() {
    override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? =
        when (workerClassName) {
            CheckWorker::class.java.name -> CheckWorker(appContext, workerParameters, updater, settings, schedule)
            DownloadWorker::class.java.name -> DownloadWorker(appContext, workerParameters, updater)
            else -> null
        }
}
