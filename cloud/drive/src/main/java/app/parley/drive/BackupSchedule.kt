package app.parley.drive

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.await
import androidx.work.workDataOf
import kotlinx.coroutines.flow.first
import java.time.Duration

/** The two pieces of unique work: one for now, and a daily net under it that also looks at what is still in Drive. */
internal class BackupSchedule(private val context: Context) {
    // Looked up at each use: the app may configure WorkManager only after this object exists.
    private val workManager get() = WorkManager.getInstance(context)

    /**
     * Starts a run promptly. Replacing is what ends a wait between retries. A run at work is not cut; one more follows it,
     * for recordings it may have missed.
     */
    suspend fun soon(network: NetworkType) {
        val states = workManager.getWorkInfosForUniqueWorkFlow(NOW).first().map { it.state }.filterNot { it.isFinished }
        when {
            WorkInfo.State.RUNNING !in states -> restart(network)
            states.size == 1 -> enqueue(network, ExistingWorkPolicy.APPEND_OR_REPLACE)
        }
    }

    /** Starts a run under a new network rule, stopping one that has the old rule. It continues where that one was. */
    fun restart(network: NetworkType) = enqueue(network, ExistingWorkPolicy.REPLACE)

    private fun enqueue(network: NetworkType, policy: ExistingWorkPolicy) {
        workManager.enqueueUniqueWork(
            NOW, policy,
            OneTimeWorkRequestBuilder<BackupWorker>().setConstraints(on(network))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build(),
        )
    }

    suspend fun daily(network: NetworkType) {
        workManager.enqueueUniquePeriodicWork(
            DAILY, ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<BackupWorker>(Duration.ofDays(1)).setConstraints(on(network))
                .setInputData(workDataOf(BackupWorker.RECONCILE to true)).build(),
        ).await()
    }

    suspend fun cancel() {
        workManager.cancelUniqueWork(NOW).await()
        workManager.cancelUniqueWork(DAILY).await()
    }

    private fun on(network: NetworkType) = Constraints.Builder().setRequiredNetworkType(network).build()

    companion object {
        const val NOW = "parley-backup-now"
        const val DAILY = "parley-backup-daily"
    }
}
