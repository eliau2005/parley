package app.parley

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import app.parley.activity.ActivityMonitor
import app.parley.background.Attention
import app.parley.background.NewCalls
import app.parley.background.SystemNetworkMonitor
import app.parley.data.DataModule
import app.parley.drive.DriveModule
import app.parley.export.ExportWork
import app.parley.export.FolderStorage
import app.parley.export.StoredLedger
import app.parley.export.TranscriptExport
import app.parley.export.TranscriptFile
import app.parley.export.exportProblem
import app.parley.player.MediaCallPlayer
import app.parley.speech.SpeechModule
import kotlinx.coroutines.CoroutineScope

/** Joins the modules. One per process: a second one would not see the first one's changes. */
@OptIn(UnstableApi::class)
class RealAppGraph(context: Context, override val appScope: CoroutineScope) : AppGraph {
    private val data = DataModule(context)
    override val recordings = data.recordings
    override val transcripts = data.transcripts
    override val settings = data.settings
    override val words = data.words
    override val hints = StoredHints(context)

    private val drive = DriveModule(context, recordings, transcripts, settings, appScope) { call, transcript ->
        TranscriptFile.of(call, transcript).bytes
    }
    override val backup = drive.backup
    override val space = drive.space
    override val audio = drive.audio
    override val audioSource = drive.dataSourceFactory

    private val speech = SpeechModule(context, recordings, transcripts, settings, audio, appScope)
    override val transcription = speech.controller

    private val update = StoreUpdates(context, settings)
    override val updates = update.controller

    override val export = TranscriptExport(
        settings, recordings, transcripts, FolderStorage(context), StoredLedger(context), ExportWork(context), Attention(context)::exportProblem,
    )

    override val workerFactories = listOfNotNull(drive.workerFactory, speech.workerFactory, update.workerFactory)

    override val network = SystemNetworkMonitor(context)
    override val player = MediaCallPlayer(context, network, appScope)
    override val newCalls = NewCalls(settings, recordings, transcription, backup, appScope)
    override val activity = ActivityMonitor(transcription, backup, settings, recordings, network, appScope)

    /** Once, from the application's onCreate: work can be scheduled only when WorkManager can be configured. */
    fun start() = speech.start()
}
