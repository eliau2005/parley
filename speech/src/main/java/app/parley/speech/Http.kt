package app.parley.speech

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/** Runs [request] and reads the answer off the main thread. Cancelling the coroutine drops the connection at once. */
internal suspend fun <T> OkHttpClient.fetch(request: Request, read: (Response) -> T): T {
    val call = newCall(request)
    try {
        return coroutineScope {
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { call.cancel() } }
            try { withContext(Dispatchers.IO) { call.execute().use(read) } } finally { watcher.cancel() }
        }
    } catch (e: IOException) {
        // A dropped connection looks like a network failure; being cancelled is not one.
        currentCoroutineContext().ensureActive()
        throw e
    }
}
