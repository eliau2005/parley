package app.parley.speech.work

import android.app.ApplicationExitInfo
import app.parley.core.AudioLocation
import app.parley.core.Engine
import app.parley.core.NewCallAge
import app.parley.core.Recording
import app.parley.core.Settings
import app.parley.core.TranscribeWhen
import app.parley.core.TranscriptStatus
import java.time.Instant

/**
 * Should this recording be transcribed at once? The first scan finds years of calls, so having no transcript is not enough:
 * only a call from the last day counts as new, and the rest waits for charging. Nor does it count once the user has
 * cancelled everything.
 */
internal fun isNewCall(recording: Recording, settings: Settings, now: Instant, cancelledAt: Instant?) =
    settings.transcribeWhen == TranscribeWhen.AFTER_CALL && recording.transcriptStatus == TranscriptStatus.NONE &&
        recording.startedAt > now - NewCallAge && (cancelledAt == null || recording.startedAt > cancelledAt)

/**
 * Did a process that ended for this [reason] end because of the phone or the user, and not of what it was doing? Phone makers
 * close apps to save battery, which must not count against the call being transcribed.
 */
internal fun isFromOutside(reason: Int) = when (reason) {
    ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED, ApplicationExitInfo.REASON_OTHER,
    ApplicationExitInfo.REASON_PERMISSION_CHANGE, ApplicationExitInfo.REASON_DEPENDENCY_DIED,
    ApplicationExitInfo.REASON_FREEZER, ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE, ApplicationExitInfo.REASON_PACKAGE_UPDATED -> true
    else -> false
}

/** Work that nobody asked for never downloads audio from the cloud over a metered connection. */
internal fun mayFetchUnasked(recording: Recording, unmetered: Boolean) =
    recording.location != AudioLocation.CLOUD_ONLY || unmetered

/**
 * The engines to try, in order. Empty means that nothing can be done now. Gemini is used only with a key and when either
 * the settings or this very request say so. The phone's own model steps in for it only where there is no transcript yet:
 * a failed attempt must not cost the user an existing one. With [mayAsk] false Gemini is no option for this call.
 */
internal fun enginesFor(
    asked: Engine?, mayAsk: Boolean, keySet: Boolean, modelsReady: Boolean, hasTranscript: Boolean,
): List<Engine> {
    val gemini = keySet && mayAsk
    val onDevice = modelsReady && (asked == Engine.ON_DEVICE || !hasTranscript || asked == null && !gemini)
    return listOfNotNull(Engine.GEMINI.takeIf { gemini }, Engine.ON_DEVICE.takeIf { onDevice })
}

/** The languages a call may be in: the one the user named for it, as long as they still have it, or all of theirs. */
internal fun languagesFor(named: String?, chosen: Set<String>): Set<String> = if (named != null && named in chosen) setOf(named) else chosen

/**
 * May Gemini get this [recording]? Unasked only when it is one of those the user has chosen. [fromDrive]: its audio is not on the phone, which takes the user's separate consent: the setting
 * or, for a call asked for by hand, [agreed], given for that one call.
 */
internal fun mayAskGemini(asked: Engine?, agreed: Boolean, settings: Settings, recording: Recording, fromDrive: Boolean): Boolean {
    val chosen = settings.geminiEnabled && settings.geminiRule.fits(recording)
    return when (asked) {
        Engine.GEMINI -> !fromDrive || agreed || chosen && settings.geminiFromDrive
        Engine.ON_DEVICE -> false
        null -> chosen && (!fromDrive || settings.geminiFromDrive)
    }
}
