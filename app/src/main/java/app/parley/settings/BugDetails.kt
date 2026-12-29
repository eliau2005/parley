package app.parley.settings

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.provider.MediaStore
import app.parley.AppGraph
import app.parley.BuildConfig
import app.parley.core.NewCallAge
import app.parley.core.Recording
import app.parley.onboarding.AllPermissions
import app.parley.onboarding.isBackgroundRestricted
import app.parley.onboarding.isGranted
import kotlinx.coroutines.flow.first
import java.time.Instant

/**
 * What decides whether calls get transcribed, for the user to paste into a bug report. Reports are public, so there is
 * nothing here about any one call: no name, number, time, file name or text, and no account. In English for whoever reads it.
 */
suspend fun bugDetails(context: Context, graph: AppGraph, now: Instant = Instant.now()): String {
    val settings = graph.settings.current()
    val calls = graph.recordings.library().first().map { it.recording }
    val work = graph.transcription.state.value
    val network = graph.network.status.value
    val exits = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 5)
    fun count(calls: List<Recording>) =
        calls.groupingBy { it.transcriptStatus }.eachCount().toSortedMap().entries.joinToString { "${it.key} ${it.value}" }.ifEmpty { "none" }
    return listOf(
        "Parley" to BuildConfig.VERSION_NAME,
        "Phone" to "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}",
        "Transcribe" to "${settings.transcribeWhen}, Gemini ${if (graph.transcription.geminiKeySet.value) settings.geminiShare.name else "off"}",
        // Only whether they were changed: the name of a folder can be private.
        "Recordings folders" to settings.recordingsFolders.map {
            when (it.volume) {
                null -> "usual"
                MediaStore.VOLUME_EXTERNAL_PRIMARY -> "chosen on the phone"
                else -> "chosen on a memory card"
            }
        }.sorted().joinToString(),
        "Call languages" to settings.callLanguages.sorted().joinToString().ifEmpty { "none" },
        "Speech model" to graph.transcription.models.value.toString(),
        "Network" to if (!network.online) "offline" else if (network.metered) "metered" else "unmetered",
        "Not allowed" to AllPermissions.filterNot(context::isGranted).joinToString { it.substringAfterLast('.') }.ifEmpty { "nothing" },
        "Battery" to when {
            context.isBackgroundRestricted() -> "restricted"
            context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName) -> "unrestricted"
            else -> "optimised"
        },
        "Last exits" to exits.joinToString { it.reason.toString() }.ifEmpty { "none" },
        "Calls from the last day" to count(calls.filter { it.startedAt > now - NewCallAge }),
        "All calls" to count(calls),
        "Queue" to "${work.queued}, running ${work.current != null}, waiting for ${work.waitingFor ?: "nothing"}",
        "Failures" to work.failures.values.groupingBy { it }.eachCount().entries.joinToString { "${it.key} ${it.value}" }.ifEmpty { "none" },
    ).joinToString("\n") { (what, value) -> "$what: $value" }
}
