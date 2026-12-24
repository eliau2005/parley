package app.parley.drive

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters

internal class BackupWorker(context: Context, params: WorkerParameters, private val runner: BackupRunner) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = when (runner.run(inputData.getBoolean(RECONCILE, false)) { isStopped }) {
        BackupRunner.Outcome.FINISHED -> Result.success()
        // After a few tries the periodic run takes over, rather than an ever longer wait.
        BackupRunner.Outcome.TRY_AGAIN -> if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.success()
    }

    companion object {
        const val RECONCILE = "reconcile"
        private const val MAX_RETRIES = 5
    }
}

internal class DriveWorkerFactory(private val runner: BackupRunner) : WorkerFactory() {
    override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? =
        if (workerClassName == BackupWorker::class.java.name) BackupWorker(appContext, workerParameters, runner) else null
}
