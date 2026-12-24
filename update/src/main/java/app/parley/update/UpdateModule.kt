package app.parley.update

import android.content.Context
import androidx.work.WorkerFactory
import app.parley.core.SettingsRepository
import app.parley.core.UpdateController
import okhttp3.OkHttpClient
import java.io.File
import java.time.Clock
import java.time.Duration

/** Updates from the GitHub releases of [repository] ("owner/name"). Make one per process. */
class UpdateModule(context: Context, settings: SettingsRepository, repository: String) {
    private val app = context.applicationContext
    private val http = OkHttpClient.Builder()
        .connectTimeout(Duration.ofSeconds(20)).readTimeout(Duration.ofSeconds(60)).build()
    private val dir = File(app.noBackupFilesDir, "update")
    private val installed = InstalledApp(app)
    private val updater = Updater(
        GitHubReleases(http, GitHubReleases.latestUrl(repository), Clock.systemUTC()), http, UpdateStore(dir), installed,
        installed.versionCode, installed.mayUpdateItself(), Clock.systemUTC(), freeSpace = { app.noBackupFilesDir.usableSpace },
    )
    private val schedule = UpdateSchedule(app)

    val controller: UpdateController = GitHubUpdateController(updater, SessionInstaller(app), schedule, settings)
    val workerFactory: WorkerFactory = UpdateWorkerFactory(updater, settings, schedule)
}
