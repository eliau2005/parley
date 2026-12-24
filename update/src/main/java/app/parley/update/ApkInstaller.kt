package app.parley.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageInstaller.SessionParams
import android.net.Uri
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException

internal interface ApkInstaller {
    /** Null when Android already lets Parley ask for an install, else the screen with that switch. */
    fun permissionScreen(): Intent?

    /**
     * Hands [apk] to Android and returns Android's question for the user, or null when Android refused the file. After the
     * question, [onFailure] hears if it was not installed for another reason than the user saying no. When it was, Android
     * ends this process.
     */
    suspend fun begin(apk: File, onFailure: () -> Unit): Intent?
}

internal class SessionInstaller(private val context: Context) : ApkInstaller {
    private val installer = context.packageManager.packageInstaller
    private val action = "${context.packageName}.UPDATE_STATUS"

    override fun permissionScreen(): Intent? =
        if (context.packageManager.canRequestPackageInstalls()) null
        else Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", context.packageName, null))

    override suspend fun begin(apk: File, onFailure: () -> Unit): Intent? = withContext(Dispatchers.IO) {
        // One left over from an earlier try holds a full copy of the file.
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val question = CompletableDeferred<Intent?>()
        try {
            val id = installer.createSession(params(apk))
            listen(id, question, onFailure)
            installer.openSession(id).use { session ->
                session.openWrite("parley.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                session.commit(statusSender(id))
            }
        } catch (_: IOException) {
            return@withContext null
        } catch (_: SecurityException) {
            return@withContext null
        }
        withTimeoutOrNull(ANSWER_WITHIN_MS) { question.await() }
    }

    private fun params(apk: File) = SessionParams(SessionParams.MODE_FULL_INSTALL).apply {
        setAppPackageName(context.packageName)
        setSize(apk.length())
        // Android may let an app update itself silently. Parley always wants the question.
        setRequireUserAction(SessionParams.USER_ACTION_REQUIRED)
    }

    /** Android fills in the result, so the intent must be mutable; it can only reach this app. */
    private fun statusSender(id: Int) = PendingIntent.getBroadcast(
        context, id, Intent(action).setPackage(context.packageName), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    ).intentSender

    private fun listen(session: Int, question: CompletableDeferred<Intent?>, onFailure: () -> Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                if (intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != session) return
                val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    question.complete(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java))
                    return
                }
                context.unregisterReceiver(this)
                // Completing it here means Android refused before asking; then the caller reports it.
                if (!question.complete(null) && status != PackageInstaller.STATUS_FAILURE_ABORTED &&
                    status != PackageInstaller.STATUS_SUCCESS
                ) onFailure()
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private companion object { const val ANSWER_WITHIN_MS = 60_000L }
}
