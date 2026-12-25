package app.parley.export

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.time.Duration

class ExportWorker(context: Context, params: WorkerParameters, private val export: TranscriptExport) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = if (export.run()) Result.success() else Result.retry()
}

/** A run that is stopped half-way loses nothing: the next one goes on with what is still to be written. */
class ExportWork(private val context: Context) : ExportSchedule {
    override fun soon() = enqueue(Duration.ofSeconds(3))
    override fun now() = enqueue(Duration.ZERO)
    override fun cancel() { WorkManager.getInstance(context).cancelUniqueWork(NAME) }

    private fun enqueue(delay: Duration) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            NAME, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<ExportWorker>().setInitialDelay(delay)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, Duration.ofMinutes(10)).build(),
        )
    }

    private companion object { const val NAME = "export-transcripts" }
}
