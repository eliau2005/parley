package app.parley.background

import android.content.Context
import android.provider.MediaStore
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import app.parley.core.BackupController
import app.parley.core.RecordingRepository
import app.parley.core.RecordingsFolder
import app.parley.core.ScanResult
import app.parley.core.SettingsRepository
import app.parley.core.TranscriptionController
import app.parley.export.ExportWorker
import app.parley.export.TranscriptExport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Duration

/** Finds new recordings and hands them on. The same steps run from the worker, when the app opens and on pull to refresh. */
class NewCalls(
    private val settings: SettingsRepository,
    private val recordings: RecordingRepository,
    private val transcription: TranscriptionController,
    private val backup: BackupController,
    private val appScope: CoroutineScope,
) {
    private val oneAtATime = Mutex()
    private val _looking = MutableStateFlow(false)
    val looking = _looking.asStateFlow()

    /** For screens: goes on when the screen closes, so that a call is never found but left unqueued. */
    fun start(): Job = appScope.launch { look() }

    /**
     * Reads calls also from [folder], or in place of [instead]. Calls already in the library stay. The answer is about [folder]
     * alone, and null when it could not be looked at.
     */
    fun readFrom(folder: RecordingsFolder, instead: RecordingsFolder? = null): Deferred<ScanResult?> = appScope.async {
        settings.update { it.readingFrom(folder, instead) }
        look(folder)
    }

    /** Calls already in the library stay, with their audio. */
    fun stopReading(folder: RecordingsFolder): Job = appScope.launch { settings.update { it.notReadingFrom(folder) } }

    /**
     * A failure is not reported to anyone: the library on screen stays as it was, and the worker looks again within
     * minutes. Returns null then, and otherwise also whether a call was still being written, and so is not
     * in the library yet, or not all of it.
     */
    suspend fun look(about: RecordingsFolder? = null): ScanResult? = oneAtATime.withLock {
        val choices = settings.current()
        if (!choices.onboardingDone) return@withLock null
        _looking.value = true
        try {
            val found = recordings.scan(about)
            transcription.queueWaiting()
            if (choices.backsUpRecordings && recordings.pendingBackup().isNotEmpty()) backup.backUpNow()
            found
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            _looking.value = false
        }
    }

    /**
     * Calls and transcripts the account already holds, from another phone or before a reinstall, join the library. This can
     * wait behind a running backup, and when it fails the next backup run goes on with it.
     */
    fun startReadingDrive(): Job = appScope.launch {
        backup.reconcile()
        transcription.queueWaiting()
    }
}

class ScanWorker(context: Context, params: WorkerParameters, private val newCalls: NewCalls) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (newCalls.look()?.unfinished == true) lookAgainSoon(applicationContext, self = tags.contains(AGAIN))
        if (tags.contains(ON_CHANGE)) armOnChange(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
        return Result.success()
    }

    companion object {
        private const val ON_CHANGE = "scan-on-change"
        private const val PERIODIC = "scan-periodic"
        private const val AGAIN = "scan-again"

        fun schedule(context: Context) {
            armOnChange(context, ExistingWorkPolicy.KEEP)
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<ScanWorker>(Duration.ofMinutes(15)).build(),
            )
        }

        /**
         * The end of a call may be written while a scan is running, when no trigger is armed to see it, and Android can put
         * the periodic scan off for hours. [self]: the work that asks is such a second look, and is not over yet.
         */
        private fun lookAgainSoon(context: Context, self: Boolean) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                AGAIN, if (self) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<ScanWorker>().addTag(AGAIN).setInitialDelay(Duration.ofMinutes(1)).build(),
            )
        }

        /** A content trigger fires once, so every run arms the next one behind itself. */
        private fun armOnChange(context: Context, policy: ExistingWorkPolicy) {
            // All audio, so whichever folders the user reads from are covered, also one chosen after this was armed.
            val whenAudioChanges = Constraints.Builder()
                .addContentUriTrigger(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true)
                .setTriggerContentUpdateDelay(Duration.ofSeconds(5))
                .setTriggerContentMaxDelay(Duration.ofMinutes(1))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                ON_CHANGE, policy,
                OneTimeWorkRequestBuilder<ScanWorker>().addTag(ON_CHANGE).setConstraints(whenAudioChanges).build(),
            )
        }
    }
}

class AppWorkerFactory(private val newCalls: NewCalls, private val export: TranscriptExport) : WorkerFactory() {
    override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? =
        when (workerClassName) {
            ScanWorker::class.java.name -> ScanWorker(appContext, workerParameters, newCalls)
            ExportWorker::class.java.name -> ExportWorker(appContext, workerParameters, export)
            else -> null
        }
}
