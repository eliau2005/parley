package app.parley

import android.content.Context
import androidx.media3.datasource.DataSource
import androidx.work.WorkerFactory
import app.parley.activity.ActivityMonitor
import app.parley.background.NetworkMonitor
import app.parley.background.NewCalls
import app.parley.core.AudioAccess
import app.parley.core.BackupController
import app.parley.core.RecordingRepository
import app.parley.core.SettingsRepository
import app.parley.core.SpaceManager
import app.parley.core.TranscriptRepository
import app.parley.core.TranscriptionController
import app.parley.core.UpdateController
import app.parley.core.WordRepository
import app.parley.export.TranscriptExport
import app.parley.player.CallPlayer
import kotlinx.coroutines.CoroutineScope

/** Everything the screens and workers need. Real in [RealAppGraph]; in-memory in debug previews and tests. */
interface AppGraph {
    /** For work that must finish whatever becomes of the screen that started it. */
    val appScope: CoroutineScope
    val recordings: RecordingRepository
    val transcripts: TranscriptRepository
    val settings: SettingsRepository
    val words: WordRepository
    val hints: Hints
    val backup: BackupController
    val space: SpaceManager
    val audio: AudioAccess
    val transcription: TranscriptionController
    val player: CallPlayer
    val network: NetworkMonitor
    val newCalls: NewCalls
    val activity: ActivityMonitor
    val updates: UpdateController
    val export: TranscriptExport

    /** Opens every URI that [AudioAccess.playbackUri] returns, on the phone or in Drive. */
    val audioSource: DataSource.Factory
    val workerFactories: List<WorkerFactory>
}

/** The application class, seen through what the rest of the app needs from it. */
interface HasAppGraph { val graph: AppGraph }

val Context.appGraph: AppGraph get() = (applicationContext as HasAppGraph).graph
