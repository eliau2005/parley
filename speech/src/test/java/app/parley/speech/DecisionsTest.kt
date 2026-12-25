package app.parley.speech

import android.app.ApplicationExitInfo
import app.parley.core.Engine
import app.parley.core.Engine.GEMINI
import app.parley.core.Engine.ON_DEVICE
import app.parley.core.Settings
import app.parley.core.TranscribeWhen
import app.parley.core.TranscriptStatus
import app.parley.speech.work.enginesFor
import app.parley.speech.work.isFromOutside
import app.parley.speech.work.isNewCall
import app.parley.speech.work.mayAskGemini
import app.parley.speech.work.mayFetchUnasked
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration

class DecisionsTest {
    private val off = Settings()
    private val on = Settings(geminiEnabled = true)

    @Test fun onlyCallsOfTheLastDayStartAtOnce() {
        fun new(mode: TranscribeWhen, hoursAgo: Long, cancelledHoursAgo: Long? = null, status: TranscriptStatus = TranscriptStatus.NONE) = isNewCall(
            recording("a", NOW - Duration.ofHours(hoursAgo)).copy(transcriptStatus = status), Settings(transcribeWhen = mode), NOW,
            cancelledHoursAgo?.let { NOW - Duration.ofHours(it) },
        )
        assertTrue(new(TranscribeWhen.AFTER_CALL, 1))
        assertFalse(new(TranscribeWhen.AFTER_CALL, 48))
        assertFalse(new(TranscribeWhen.WHILE_CHARGING, 1))
        assertFalse(new(TranscribeWhen.MANUAL, 1))
        assertFalse(new(TranscribeWhen.AFTER_CALL, 1, status = TranscriptStatus.QUEUED))
        assertFalse(new(TranscribeWhen.AFTER_CALL, 3, cancelledHoursAgo = 2))
        assertTrue(new(TranscribeWhen.AFTER_CALL, 1, cancelledHoursAgo = 2))
    }

    @Test fun geminiNeedsAKeyAndConsent() {
        assertEquals(listOf(ON_DEVICE), enginesFor(null, mayAskGemini(null, false, off, fromDrive = false), keySet = true, modelsReady = true, hasTranscript = false))
        assertEquals(listOf(ON_DEVICE), enginesFor(null, mayAskGemini(null, false, on, fromDrive = false), keySet = false, modelsReady = true, hasTranscript = false))
        assertEquals(listOf(GEMINI, ON_DEVICE), enginesFor(null, mayAskGemini(null, false, on, fromDrive = false), keySet = true, modelsReady = true, hasTranscript = false))
        assertEquals(listOf(GEMINI, ON_DEVICE), enginesFor(GEMINI, mayAskGemini(GEMINI, false, off, fromDrive = false), keySet = true, modelsReady = true, hasTranscript = false))
        assertEquals(listOf(ON_DEVICE), enginesFor(ON_DEVICE, mayAskGemini(ON_DEVICE, false, on, fromDrive = false), keySet = true, modelsReady = true, hasTranscript = true))
    }

    @Test fun audioFromDriveNeedsConsentOfItsOwn() {
        val both = on.copy(geminiFromDrive = true)
        fun may(asked: Engine?, settings: Settings, agreed: Boolean = false) = mayAskGemini(asked, agreed, settings, fromDrive = true)
        assertFalse(may(null, on))
        assertTrue(may(null, both))
        assertFalse(may(null, off.copy(geminiFromDrive = true)))
        assertTrue(may(GEMINI, off, agreed = true))
        assertFalse(may(GEMINI, on))
        assertTrue(may(GEMINI, both))
        assertFalse(may(ON_DEVICE, both, agreed = true))
    }

    @Test fun failedGeminiMustNotCostAnExistingTranscript() {
        assertEquals(listOf(GEMINI), enginesFor(GEMINI, mayAskGemini(GEMINI, false, on, fromDrive = false), keySet = true, modelsReady = true, hasTranscript = true))
        assertEquals(listOf(GEMINI), enginesFor(null, mayAskGemini(null, false, on, fromDrive = false), keySet = true, modelsReady = true, hasTranscript = true))
        assertTrue(enginesFor(GEMINI, mayAskGemini(GEMINI, false, off, fromDrive = false), keySet = false, modelsReady = true, hasTranscript = true).isEmpty())
    }

    @Test fun withoutModelsThereIsOnlyGemini() {
        assertTrue(enginesFor(null, mayAskGemini(null, false, off, fromDrive = false), keySet = true, modelsReady = false, hasTranscript = false).isEmpty())
        assertEquals(listOf(GEMINI), enginesFor(null, mayAskGemini(null, false, on, fromDrive = false), keySet = true, modelsReady = false, hasTranscript = false))
    }

    @Test fun backlogDoesNotSpendMobileData() {
        assertTrue(mayFetchUnasked(recording("a"), unmetered = false))
        assertFalse(mayFetchUnasked(recording("a", local = false), unmetered = false))
        assertTrue(mayFetchUnasked(recording("a", local = false), unmetered = true))
    }

    @Test fun onlyWhatTheAppDidItselfCountsAgainstARecording() {
        listOf(ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_OTHER, ApplicationExitInfo.REASON_PACKAGE_UPDATED)
            .forEach { assertTrue("$it", isFromOutside(it)) }
        listOf(ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_ANR)
            .forEach { assertFalse("$it", isFromOutside(it)) }
    }
}
