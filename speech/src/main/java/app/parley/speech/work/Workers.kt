package app.parley.speech.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import app.parley.speech.R
import app.parley.speech.models.ModelStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.io.IOException
import java.time.Duration
import java.time.Instant

/** The background jobs: requests at once, the backlog while charging, and the model download. */
internal class SpeechWork(private val workManager: () -> WorkManager) {

    /**
     * [running]: a runner is at work and will see new requests itself, so it must not be torn down. [soon]: a call that has
     * just ended or that the user is waiting for, which Android should not put off.
     */
    fun startRequests(running: Boolean, soon: Boolean) {
        // Replacing one that sits out its waiting time after a failure starts this one now.
        val policy = if (running) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE
        workManager().enqueueUniqueWork(REQUESTS, policy, requestsWork(soon))
    }

    fun startBacklog(delay: Duration = Duration.ZERO, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
        val request = OneTimeWorkRequestBuilder<TranscriptionWorker>()
            .setConstraints(Constraints.Builder().setRequiresCharging(true).build())
            .setInputData(workDataOf(TranscriptionWorker.BACKLOG to true))
            .setInitialDelay(delay)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, Duration.ofMinutes(5)).build()
        workManager().enqueueUniqueWork(BACKLOG, policy, request)
    }

    /**
     * Comes back for what a pass had to leave: once there is a [network] of that kind, or else after [delay]. [self]: the
     * work that asks is itself such a second visit, and must not cancel itself.
     */
    fun startLater(backlog: Boolean, network: NetworkType?, delay: Duration, self: Boolean) {
        val constraints = Constraints.Builder().setRequiredNetworkType(network ?: NetworkType.CONNECTED).setRequiresCharging(backlog)
        val request = OneTimeWorkRequestBuilder<TranscriptionWorker>()
            .setConstraints(constraints.build())
            .setInputData(workDataOf(TranscriptionWorker.BACKLOG to backlog, TranscriptionWorker.LATER to true))
            .setInitialDelay(if (network == null) delay else Duration.ZERO)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, Duration.ofMinutes(5)).build()
        workManager().enqueueUniqueWork(
            if (backlog) BACKLOG_LATER else REQUESTS_LATER, if (self) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE, request,
        )
    }

    /** Is anything going to serve the requests, now or later? */
    suspend fun requestsScheduled() = listOf(REQUESTS, REQUESTS_LATER).any { pending(it) }

    fun cancelBacklog() {
        workManager().cancelUniqueWork(BACKLOG)
        workManager().cancelUniqueWork(BACKLOG_LATER)
    }

    /** Returns once all have been told to stop. */
    suspend fun cancelTranscription() {
        for (name in listOf(REQUESTS, REQUESTS_LATER, BACKLOG, BACKLOG_LATER)) workManager().cancelUniqueWork(name).await()
    }

    fun startDownload(allowMetered: Boolean) {
        val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(if (allowMetered) NetworkType.CONNECTED else NetworkType.UNMETERED).build(),
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, Duration.ofSeconds(15)).build()
        workManager().enqueueUniqueWork(DOWNLOAD, ExistingWorkPolicy.REPLACE, request)
    }

    suspend fun cancelDownload() { workManager().cancelUniqueWork(DOWNLOAD).await() }

    suspend fun downloadPending(): Boolean = pending(DOWNLOAD)

    private suspend fun pending(name: String) = workManager().getWorkInfosForUniqueWorkFlow(name).first().any { !it.state.isFinished }

    companion object {
        const val REQUESTS = "parley-transcribe"
        const val REQUESTS_LATER = "parley-transcribe-later"
        const val BACKLOG = "parley-transcribe-backlog"
        const val BACKLOG_LATER = "parley-transcribe-backlog-later"
        const val DOWNLOAD = "parley-speech-models"
    }
}

internal fun requestsWork(soon: Boolean) = OneTimeWorkRequestBuilder<TranscriptionWorker>()
    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, Duration.ofSeconds(30))
    .apply { if (soon) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }
    .build()

internal class TranscriptionWorker(
    context: Context, params: WorkerParameters, private val runner: TranscriptionRunner, private val work: SpeechWork,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val backlog = inputData.getBoolean(BACKLOG, false)
        val end = try {
            runner.run(backlog) { showOngoing(R.string.speech_transcribing) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The library or the queue could not be read. Whatever was waiting still is.
            Log.w(TAG, "Pass failed: ${e.javaClass.simpleName}")
            return Result.retry()
        }
        // While this work tries again by itself, it will find out the rest again too.
        if (end.retry) return Result.retry()
        if (end.network != null || end.quotaAt != null) {
            val delay = end.quotaAt?.let { Duration.between(Instant.now(), it) }?.coerceAtLeast(Duration.ofSeconds(5)) ?: Duration.ZERO
            work.startLater(backlog, end.network, delay, self = inputData.getBoolean(LATER, false))
        }
        return Result.success()
    }

    override suspend fun getForegroundInfo() = ongoing(R.string.speech_transcribing)

    companion object {
        const val BACKLOG = "backlog"
        const val LATER = "later"
    }
}

internal class ModelDownloadWorker(
    context: Context, params: WorkerParameters, private val models: ModelStore, private val onReady: suspend () -> Unit,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = try {
        showOngoing(R.string.speech_downloading)
        if (models.download()) {
            onReady()
            Result.success()
        } else {
            Result.failure()
        }
    } catch (_: IOException) {
        // It counts every interruption too, such as leaving the Wi-Fi. So the user is told, but the download is not dropped:
        // without the model no call is ever transcribed.
        if (runAttemptCount >= TELL_AFTER) models.markFailed(ModelStore.NO_NETWORK)
        Result.retry()
    }

    override suspend fun getForegroundInfo() = ongoing(R.string.speech_downloading)

    private companion object { const val TELL_AFTER = 5 }
}

/**
 * Keeps the work going past the ten minutes that a plain job may take. Android allows this only while the app is in use;
 * otherwise the work goes on as a plain job.
 */
private suspend fun CoroutineWorker.showOngoing(text: Int) {
    try {
        setForeground(ongoing(text))
    } catch (e: CancellationException) {
        throw e
    } catch (e: IllegalStateException) {
        Log.i(TAG, "Working without a foreground service")
    }
}

private fun CoroutineWorker.ongoing(text: Int): ForegroundInfo {
    val manager = applicationContext.getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(
        NotificationChannel(CHANNEL, applicationContext.getString(R.string.speech_channel), NotificationManager.IMPORTANCE_LOW),
    )
    val notification = NotificationCompat.Builder(applicationContext, CHANNEL)
        .setSmallIcon(R.drawable.speech_notification)
        .setContentTitle(applicationContext.getString(text))
        .setProgress(0, 0, true)
        .setOngoing(true)
        .build()
    return ForegroundInfo(text, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
}

private const val TAG = "ParleySpeech"
private const val CHANNEL = "speech"

internal class SpeechWorkerFactory(
    private val runner: () -> TranscriptionRunner, private val work: SpeechWork, private val models: () -> ModelStore, private val onModelsReady: suspend () -> Unit,
) : WorkerFactory() {
    override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? =
        when (workerClassName) {
            TranscriptionWorker::class.java.name -> TranscriptionWorker(appContext, workerParameters, runner(), work)
            ModelDownloadWorker::class.java.name -> ModelDownloadWorker(appContext, workerParameters, models(), onModelsReady)
            else -> null
        }
}
