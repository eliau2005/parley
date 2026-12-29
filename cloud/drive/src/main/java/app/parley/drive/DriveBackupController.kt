package app.parley.drive

import android.content.Intent
import android.net.Uri
import androidx.work.NetworkType
import app.parley.core.BackupController
import app.parley.core.BackupProblem
import app.parley.core.BackupState
import app.parley.core.ConnectStep
import app.parley.core.RecordingRepository
import app.parley.core.Settings
import app.parley.core.SettingsRepository
import app.parley.core.TranscriptRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

internal class DriveBackupController(
    private val authorizer: Authorizer,
    private val tokens: TokenSource,
    private val client: DriveClient,
    private val store: DriveStore,
    private val status: BackupStatus,
    private val recordings: RecordingRepository,
    private val transcripts: TranscriptRepository,
    private val settings: SettingsRepository,
    private val runner: BackupRunner,
    private val reconciler: Reconciler,
    private val schedule: BackupSchedule,
    private val appScope: CoroutineScope,
) : BackupController {
    private val scheduling = Mutex()

    override val state: StateFlow<BackupState> get() = status.state

    override suspend fun connect(): ConnectStep = step { authorizer.authorize(account = null) }

    override suspend fun finishConnect(result: Intent?): ConnectStep = step { authorizer.fromConsent(result) }

    private suspend fun step(ask: suspend () -> Grant): ConnectStep = try {
        when (val grant = ask()) {
            is Grant.Consent -> ConnectStep.NeedsConsent(grant.intentSender)
            is Grant.Token -> { finish(grant.value); ConnectStep.Connected }
        }
    } catch (e: DriveException) {
        status.report(e.problem)
        ConnectStep.Failed(e.problem, e.message)
    }

    private suspend fun finish(token: String) {
        // The account may be another one, and a run must not change accounts halfway. It is started again below.
        stopWork()
        try {
            runner.alone { enter(token) }
        } finally {
            reschedule()
        }
    }

    private suspend fun enter(token: String) {
        tokens.accept(token)
        try {
            val email = client.accountEmail() ?: throw DriveException(BackupProblem.OTHER, "Drive did not name the account")
            val known = recordings.library().first().mapNotNullTo(mutableSetOf()) { it.recording.remote?.fileId }
            status.remember { it.connectedTo(email, known) }
            status.report(null)
        } catch (e: IOException) {
            // A token whose account is not established must not be used for the one connected before.
            tokens.forget()
            throw e
        }
    }

    override suspend fun disconnect() {
        // Google's own grant is left alone. The user can withdraw it in their Google Account.
        status.remember { it.disconnected() }
        status.update { BackupState() }
        schedule.cancel()
        tokens.forget()
    }

    override fun backUpNow() {
        appScope.launch {
            scheduling.withLock {
                val wanted = settings.current()
                if (!wanted.backupEnabled || !store.memory.connected) return@withLock
                schedule.soon(wanted.network())
            }
        }
    }

    override suspend fun reschedule() = scheduling.withLock {
        val wanted = settings.current()
        if (!wanted.backupEnabled || !store.memory.connected) {
            stopWork()
            return@withLock
        }
        val network = wanted.network()
        schedule.daily(network)
        if (store.memory.scheduledNetwork != network.name) {
            schedule.restart(network)
            store.update { it.copy(scheduledNetwork = network.name) }
        }
    }

    /** What the process ended too soon to schedule is found by the daily run. */
    override suspend fun watchTranscripts() = settings.settings.map { it.backsUpTranscripts }.distinctUntilChanged().collectLatest { on ->
        if (!on) return@collectLatest
        // The file also says who the call was with.
        val calls = recordings.library().map { items -> items.map { it.recording.run { listOf(id, contactName, number, durationMs, startedAt) } } }
            .distinctUntilChanged().flowOn(Dispatchers.Default)
        // What there is at first is not a change.
        merge(transcripts.withWords().drop(1), calls.drop(1)).conflate().collect {
            backUpNow()
            // Several corrections in a row need not each have a run of their own.
            delay(PAUSE_MS)
        }
    }

    private suspend fun stopWork() {
        schedule.cancel()
        store.update { it.copy(scheduledNetwork = null) }
    }

    override suspend fun folderIntent(): Intent? = store.memory.folders[DriveFolders.ROOT]?.let {
        Intent(Intent.ACTION_VIEW, Uri.parse("https://drive.google.com/drive/folders/$it"))
    }

    override suspend fun reconcile(): Result<Unit> = try {
        val problem = runner.alone {
            // Remembered, so that the next run does what this one may not get to.
            store.update { it.copy(restorePending = true) }
            reconciler.reconcile()
        }
        status.accountWorks()
        if (problem != null) backUpNow()
        Result.success(Unit)
    } catch (e: IOException) {
        if (e is DriveException) status.report(e.problem)
        backUpNow()
        Result.failure(e)
    }

    private fun Settings.network() = if (backupOnMeteredNetwork) NetworkType.CONNECTED else NetworkType.UNMETERED

    private companion object { const val PAUSE_MS = 30_000L }
}
