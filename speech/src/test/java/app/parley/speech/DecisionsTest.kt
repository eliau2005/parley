package app.parley.speech

import android.app.ApplicationExitInfo
import app.parley.core.CallLength
import app.parley.core.Engine
import app.parley.core.Engine.GEMINI
import app.parley.core.Engine.ON_DEVICE
import app.parley.core.GeminiRule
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
    private val call = recording("a")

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
        assertEquals(listOf(ON_DEVICE), enginesFor(null, mayAskGemini(null, false, off, call, fromDrive = false), keySet = true, modelsReady = true, hasTranscript = false))
        assertEquals(listOf(ON_DEVICE), enginesFor(null, mayAskGemini(null, false, on, call, fromDrive = false), keySet = false, modelsReady = true, hasTranscript = false))
        assertEquals(listOf(GEMINI, ON_DEVICE), enginesFor(null, mayAskGemini(null, false, on, call, fromDrive = false), keySet = true, modelsReady = true, hasTranscript = false))
        assertEquals(listOf(GEMINI, ON_DEVICE), enginesFor(GEMINI, mayAskGemini(GEMINI, false, off, call, fromDrive = false), keySet = true, modelsReady = true, hasTranscript = false))
        assertEquals(listOf(ON_DEVICE), enginesFor(ON_DEVICE, mayAskGemini(ON_DEVICE, false, on, call, fromDrive = false), keySet = true, modelsReady = true, hasTranscript = true))
    }

    @Test fun audioFromDriveNeedsConsentOfItsOwn() {
        val both = on.copy(geminiFromDrive = true)
        fun may(asked: Engine?, settings: Settings, agreed: Boolean = false) = mayAskGemini(asked, agreed, settings, call, fromDrive = true)
        assertFalse(may(null, on))
        assertTrue(may(null, both))
        assertFalse(may(null, off.copy(geminiFromDrive = true)))
        assertTrue(may(GEMINI, off, agreed = true))
        assertFalse(may(GEMINI, on))
        assertTrue(may(GEMINI, both))
        assertFalse(may(ON_DEVICE, both, agreed = true))
    }

    @Test fun onlyChosenCallsGoToGeminiUnasked() {
        val minute = 60_000L
        fun may(rule: GeminiRule, number: String? = "050", ms: Long = 5 * minute, asked: Engine? = null) = mayAskGemini(
            asked, false, on.copy(geminiRule = rule), recording("a", number = number).copy(durationMs = ms), fromDrive = false,
        )
        val dana = GeminiRule(people = setOf("050"))
        assertTrue(may(dana))
        assertFalse(may(dana, "052"))
        assertFalse("nobody knows who it was", may(dana, null))
        assertTrue(may(GeminiRule(), null))

        val long = GeminiRule(length = CallLength.AT_LEAST, minutes = 5)
        assertEquals(listOf(false, true, true), listOf(5 * minute - 1, 5 * minute, 9 * minute).map { may(long, ms = it) })
        val short = GeminiRule(length = CallLength.AT_MOST, minutes = 5)
        assertEquals(listOf(true, true, false, false), listOf(1, 5 * minute, 5 * minute + 1, 0).map { may(short, ms = it) })

        val both = long.copy(people = setOf("050"))
        assertTrue(may(both))
        assertFalse(may(both, "052"))
        assertFalse(may(both, ms = minute))
        assertTrue("by hand any call", may(both, "052", minute, GEMINI))
    }

    @Test fun failedGeminiMustNotCostAnExistingTranscript() {
        assertEquals(listOf(GEMINI), enginesFor(GEMINI, mayAskGemini(GEMINI, false, on, call, fromDrive = false), keySet = true, modelsReady = true, hasTranscript = true))
        assertEquals(listOf(GEMINI), enginesFor(null, mayAskGemini(null, false, on, call, fromDrive = false), keySet = true, modelsReady = true, hasTranscript = true))
        assertTrue(enginesFor(GEMINI, mayAskGemini(GEMINI, false, off, call, fromDrive = false), keySet = false, modelsReady = true, hasTranscript = true).isEmpty())
    }

    @Test fun withoutModelsThereIsOnlyGemini() {
        assertTrue(enginesFor(null, mayAskGemini(null, false, off, call, fromDrive = false), keySet = true, modelsReady = false, hasTranscript = false).isEmpty())
        assertEquals(listOf(GEMINI), enginesFor(null, mayAskGemini(null, false, on, call, fromDrive = false), keySet = true, modelsReady = false, hasTranscript = false))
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
