package app.parley.core

import android.content.Intent
import kotlinx.coroutines.flow.StateFlow
import java.time.Instant

// ---------------------------------------------------------------- updates from GitHub Releases (:update)

data class AppUpdate(
    val version: String,
    /** What changed, in English, as short Markdown ("### New", "- …"). */
    val notes: String,
    val sizeBytes: Long,
)

/** [AVAILABLE]: known, and downloaded by itself on an unmetered network. [READY]: downloaded and checked. */
enum class UpdateStage { AVAILABLE, DOWNLOADING, READY }

/** [NOT_VERIFIED]: the file was not what the release promised, or not signed like this app. It was deleted. */
enum class UpdateProblem { NO_NETWORK, RATE_LIMITED, NOT_VERIFIED, NEEDS_NEWER_ANDROID, NO_SPACE, INSTALL_FAILED, OTHER }

data class UpdateState(
    /** False when a store installed Parley and so updates it, and in debug builds. Then show nothing about updates. */
    val supported: Boolean = false,
    val checking: Boolean = false,
    /** Null when the installed version is the newest one known. */
    val update: AppUpdate? = null,
    val stage: UpdateStage = UpdateStage.AVAILABLE,
    /** 0..100 while [stage] is DOWNLOADING. */
    val percent: Int = 0,
    val lastCheckedAt: Instant? = null,
    val problem: UpdateProblem? = null,
)

sealed interface InstallStep {
    /** Start this from the screen: it is Android's own question whether to update. */
    data class Confirm(val intent: Intent) : InstallStep
    /** Android's switch that lets Parley install updates is off. Start this, then call [UpdateController.install] again. */
    data class NeedsPermission(val intent: Intent) : InstallStep
    /** Nothing changed on the phone. [UpdateState.problem] says why; null when that version is no longer the one on offer. */
    data object Failed : InstallStep
}

/** Never installs by itself: [install] is for the user's tap only, and Android asks once more. */
interface UpdateController {
    val state: StateFlow<UpdateState>
    /** Asked for by hand: looks now, whatever the settings say. */
    suspend fun checkNow()
    /** Parley was opened: looks too, unless the settings say not to or the last look was within the hour. */
    suspend fun opened()
    /** Downloads the known update now, or once there is an unmetered network. */
    fun download(allowMetered: Boolean)
    suspend fun install(): InstallStep
    /** Applies the current settings to the daily check. Call at app start and after changing the setting. */
    suspend fun reschedule()
}
