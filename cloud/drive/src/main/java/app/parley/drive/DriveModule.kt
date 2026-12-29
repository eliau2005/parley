package app.parley.drive

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.work.WorkerFactory
import app.parley.core.AudioAccess
import app.parley.core.BackupController
import app.parley.core.Recording
import app.parley.core.RecordingRepository
import app.parley.core.SettingsRepository
import app.parley.core.SpaceManager
import app.parley.core.Transcript
import app.parley.core.TranscriptRepository
import kotlinx.coroutines.CoroutineScope
import okhttp3.OkHttpClient
import java.io.File
import java.time.Duration

/** Everything about the user's Google Drive. Make one per process. */
class DriveModule(
    context: Context,
    recordings: RecordingRepository,
    transcripts: TranscriptRepository,
    settings: SettingsRepository,
    appScope: CoroutineScope,
    /** The content of the file for a transcript, as docs/TRANSCRIPT-FILES.md describes it. */
    transcriptFile: (Recording, Transcript) -> ByteArray,
) {
    private val app = context.applicationContext
    private val store = DriveStore(File(app.noBackupFilesDir, "drive.json"))
    private val authorizer = GoogleAuthorizer(app)
    private val tokens = TokenSource(authorizer, store)
    private val http = OkHttpClient.Builder()
        .connectTimeout(Duration.ofSeconds(20)).readTimeout(Duration.ofSeconds(60)).writeTimeout(Duration.ofSeconds(60))
        .build()
    private val client = DriveClient(DriveHttp(http, tokens))
    private val phone = MediaStoreAudio(app)
    private val status = BackupStatus(store)
    private val reconciler = Reconciler(recordings, client, store)
    private val runner =
        BackupRunner(
            recordings, settings, client, store, status, Uploader(client, store, phone), reconciler,
            TranscriptBackup(recordings, transcripts, client, store, status, transcriptFile),
        )

    val backup: BackupController = DriveBackupController(
        authorizer, tokens, client, store, status, recordings, transcripts, settings, runner, reconciler, BackupSchedule(app), appScope,
    )

    /** For the Free up space screen only. */
    val space: SpaceManager = DriveSpaceManager(recordings, client, phone, MediaStoreRemoval(app))

    val audio: AudioAccess = DriveAudioAccess(client, phone, File(app.cacheDir, "drive-audio"))

    /** For the player: opens both kinds of URI that [AudioAccess.playbackUri] returns. */
    @get:OptIn(UnstableApi::class)
    val dataSourceFactory: DataSource.Factory = DefaultDataSource.Factory(app, DriveDataSource.Factory(client))

    val workerFactory: WorkerFactory = DriveWorkerFactory(runner)
}
