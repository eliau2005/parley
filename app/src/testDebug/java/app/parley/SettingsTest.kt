package app.parley

import androidx.compose.ui.platform.UriHandler
import androidx.lifecycle.SavedStateHandle
import app.parley.core.AppLanguage
import app.parley.core.BackupContent
import app.parley.core.BackupProblem
import app.parley.core.BackupState
import app.parley.core.CallLength
import app.parley.core.ConnectStep
import app.parley.core.GeminiKeyCheck
import app.parley.core.GeminiModel
import app.parley.core.GeminiModels
import app.parley.core.GeminiRule
import app.parley.core.Settings
import app.parley.fake.FakeAppGraph
import app.parley.onboarding.OnboardingStep
import app.parley.onboarding.OnboardingViewModel
import app.parley.settings.GeminiCallsViewModel
import app.parley.settings.GeminiDialog
import app.parley.settings.GeminiShare
import app.parley.settings.ModelList
import app.parley.settings.SettingsViewModel
import app.parley.settings.appLanguage
import app.parley.settings.geminiShare
import app.parley.ui.common.QuietUriHandler
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SettingsTest {
    @get:Rule val main = MainDispatcherRule()

    private val graph by lazy { FakeAppGraph(RuntimeEnvironment.getApplication(), MainScope(), settings = Settings()) }
    private val settings get() = graph.settings.settings.value

    @Test fun `backup turns on only after Google agreed`() {
        graph.backup.state.value = BackupState()
        graph.backup.connectResult = ConnectStep.Failed(BackupProblem.NO_NETWORK, null)
        val viewModel = SettingsViewModel(graph)
        viewModel.setBackup(true)
        assertFalse(settings.backupEnabled)
        assertEquals(BackupProblem.NO_NETWORK, viewModel.connector.state.value.problem)

        graph.backup.connectResult = ConnectStep.Connected
        viewModel.setBackup(true)
        assertTrue(settings.backupEnabled)
        assertEquals(1 to 1, graph.backup.runs to graph.backup.reconciled)
        assertEquals("calls found in Drive are queued", 1, graph.transcription.queueings)
    }

    @Test fun `what to back up is recordings until the user chooses, and a choice starts a run`() {
        val viewModel = SettingsViewModel(graph)
        assertEquals(BackupContent.RECORDINGS, settings.backupContent)
        viewModel.setBackupContent(BackupContent.BOTH)
        assertEquals(BackupContent.BOTH to 1, settings.backupContent to graph.backup.runs)
        assertFalse("choosing does not turn backup on", settings.backupEnabled)
    }

    @Test fun `restoring looks in Drive, and what it finds is queued`() {
        SettingsViewModel(graph).restore()
        assertEquals(1 to 1, graph.backup.reconciled to graph.transcription.queueings)
    }

    @Test fun `closing Google's screen leaves everything as it was`() {
        val viewModel = SettingsViewModel(graph)
        viewModel.connector.onConsentResult(granted = false, data = null)
        assertFalse(settings.backupEnabled || viewModel.connector.state.value.busy)
    }

    @Test fun `Gemini needs both consent and a valid key`() = runTest {
        val viewModel = SettingsViewModel(graph)
        viewModel.connectGemini()
        assertFalse(settings.geminiEnabled)
        val calls = GeminiCallsViewModel(graph)
        calls.save(GeminiShare.ALL, GeminiRule())
        assertFalse("not without a key", settings.geminiEnabled)

        graph.transcription.keyCheck = GeminiKeyCheck.INVALID
        viewModel.acceptGemini("wrong")
        assertFalse(settings.geminiEnabled)
        assertEquals(GeminiDialog.Open(problem = GeminiKeyCheck.INVALID), viewModel.state.first { !it.loading }.geminiDialog)

        graph.transcription.keyCheck = GeminiKeyCheck.VALID
        viewModel.acceptGemini("right")
        assertTrue(graph.transcription.geminiKeySet.value)
        assertEquals(GeminiDialog.Connected, viewModel.state.first { !it.loading }.geminiDialog)
        assertFalse("a key alone sends nothing", settings.geminiEnabled)

        val before = graph.transcription.rescheduled
        val rule = GeminiRule(setOf("050"), CallLength.AT_LEAST, 3)
        calls.save(GeminiShare.SOME, rule)
        assertEquals(GeminiShare.SOME to rule, settings.geminiShare to settings.geminiRule)
        calls.save(GeminiShare.NONE, rule)
        assertEquals(GeminiShare.NONE, settings.geminiShare)
        calls.save(GeminiShare.ALL, rule)
        assertEquals(GeminiShare.ALL to GeminiRule(), settings.geminiShare to settings.geminiRule)
        calls.save(GeminiShare.SOME, rule)

        viewModel.removeGeminiKey()
        assertFalse(settings.geminiEnabled || graph.transcription.geminiKeySet.value)
        assertEquals("the people go with the key", GeminiRule(), settings.geminiRule)
        assertEquals("each change reaches the schedule", before + 5, graph.transcription.rescheduled)
    }

    @Test fun `a new key does not take up what was agreed for an older one`() {
        graph.settings.settings.value = Settings(geminiEnabled = true, geminiFromDrive = true)
        SettingsViewModel(graph).acceptGemini("right")
        assertFalse(settings.geminiEnabled || settings.geminiFromDrive)
    }

    @Test fun `calls in Drive need a yes of their own, which ends with Gemini`() {
        val viewModel = SettingsViewModel(graph)
        val calls = GeminiCallsViewModel(graph)
        viewModel.setGeminiFromDrive(true)
        assertFalse("not without Gemini", settings.geminiFromDrive)
        fun agreeToBoth() {
            viewModel.acceptGemini("right")
            calls.save(GeminiShare.ALL, GeminiRule())
            assertFalse("the first yes does not include Drive", settings.geminiFromDrive)
            viewModel.setGeminiFromDrive(true)
            assertTrue(settings.geminiFromDrive)
        }
        agreeToBoth()
        viewModel.setGeminiFromDrive(false)
        assertTrue(settings.geminiEnabled && !settings.geminiFromDrive)
        viewModel.setGeminiFromDrive(true)
        calls.save(GeminiShare.NONE, GeminiRule())
        assertFalse(settings.geminiEnabled || settings.geminiFromDrive)
        agreeToBoth()
        viewModel.removeGeminiKey()
        assertFalse(settings.geminiEnabled || settings.geminiFromDrive)
    }

    @Test fun `choosing a model reaches the schedule, and ends with the key`() = runTest {
        val viewModel = SettingsViewModel(graph)
        viewModel.acceptGemini("right")
        graph.transcription.geminiModels.value = GeminiModels(listOf(GeminiModel("gemini-9", "Nine")), refused = setOf("gemini-9"))
        val before = graph.transcription.rescheduled
        viewModel.setGeminiModel("gemini-9")
        assertEquals("gemini-9", settings.geminiModel)
        assertTrue("choosing it again tries it again", graph.transcription.geminiModels.value.refused.isEmpty())
        assertEquals(before + 1, graph.transcription.rescheduled)

        graph.transcription.modelsReachable = false
        viewModel.refreshGeminiModels()
        val offline = viewModel.state.first { !it.loading }
        assertEquals(ModelList.UNREACHABLE, offline.modelList)
        assertEquals("the last list stays", 1, offline.geminiModels.listed.size)

        GeminiCallsViewModel(graph).save(GeminiShare.NONE, GeminiRule())
        assertEquals("gemini-9", settings.geminiModel)
        viewModel.removeGeminiKey()
        assertEquals(null, settings.geminiModel)
    }

    @Test fun `cancelling while the key is checked turns nothing on`() {
        val viewModel = SettingsViewModel(graph)
        viewModel.connectGemini()
        val gate = CompletableDeferred<Unit>().also { graph.transcription.keyCheckGate = it }
        viewModel.acceptGemini("slow")
        viewModel.closeGeminiDialog()
        gate.complete(Unit)
        assertFalse(settings.geminiEnabled || graph.transcription.geminiKeySet.value)
    }

    @Test fun `every onboarding step can be passed, and the end starts the first scan`() {
        val saved = SavedStateHandle()
        val viewModel = OnboardingViewModel(graph, saved)
        repeat(2) { viewModel.next() }
        assertEquals("a language has to be chosen", OnboardingStep.LANGUAGES, viewModel.state.value.step)
        viewModel.setLanguages(setOf("en"))
        repeat(3) { viewModel.next() }
        assertEquals(OnboardingStep.BACKUP, viewModel.state.value.step)
        assertEquals("kept after process death", OnboardingStep.BACKUP, OnboardingViewModel(graph, saved).state.value.step)
        viewModel.next()
        assertTrue(settings.onboardingDone)
        assertFalse(settings.backupEnabled)
        assertEquals(1, graph.recordings.scans)
    }

    @Test fun `the language choice is Android's own per-app setting`() {
        val context = RuntimeEnvironment.getApplication()
        AppLanguage.entries.reversed().forEach {
            context.appLanguage = it
            assertEquals(it, context.appLanguage)
        }
    }

    @Test fun `each language has its own privacy page, and a phone without a browser ignores the link`() {
        val pages = listOf("en", "iw").map {
            RuntimeEnvironment.setQualifiers("+$it")
            RuntimeEnvironment.getApplication().getString(R.string.privacy_url)
        }
        assertEquals(listOf("https://eliau2005.github.io/parley/privacy/", "https://eliau2005.github.io/parley/he/privacy/"), pages)
        QuietUriHandler(object : UriHandler {
            override fun openUri(uri: String) = throw IllegalArgumentException("no browser")
        }).openUri(pages[0])
    }
}
