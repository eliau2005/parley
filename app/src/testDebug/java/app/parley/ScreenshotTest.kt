package app.parley

import android.Manifest.permission.READ_MEDIA_AUDIO
import android.app.ActivityManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import app.parley.languages.languageName
import app.parley.fake.SampleData
import app.parley.core.RestoreState
import app.parley.core.Settings
import app.parley.activity.ActivitySheet
import app.parley.activity.ActivityViewModel
import app.parley.background.NetworkStatus
import app.parley.backup.ConnectState
import app.parley.call.CallRoute
import app.parley.call.CallViewModel
import app.parley.core.RecordingsFolder
import app.parley.core.AppUpdate
import app.parley.core.BackupContent
import app.parley.core.BackupProblem
import app.parley.core.BackupState
import app.parley.core.GeminiKeyCheck
import app.parley.core.GeminiModel
import app.parley.core.GeminiModels
import app.parley.core.GeminiRule
import app.parley.core.CallLength
import app.parley.core.InstallStep
import app.parley.core.LearnedWord
import app.parley.core.ModelState
import app.parley.core.Occurrences
import app.parley.core.Speaker
import app.parley.core.TranscriptStatus
import app.parley.core.TranscriptionFailure
import app.parley.core.TranscriptionJob
import app.parley.core.TranscriptionPhase
import app.parley.core.TranscriptionState
import app.parley.core.UpdateProblem
import app.parley.core.UpdateStage
import app.parley.core.WaitingFor
import app.parley.core.WordChange
import app.parley.export.ExportProblem
import app.parley.fake.FakeAppGraph
import app.parley.freeup.FileAge
import app.parley.freeup.FreeUpActions
import app.parley.freeup.FreeUpRoute
import app.parley.freeup.FreeUpScreen
import app.parley.freeup.FreeUpStep
import app.parley.freeup.FreeUpUiState
import app.parley.freeup.FreeUpViewModel
import app.parley.library.PersonScreen
import app.parley.library.PersonViewModel
import app.parley.navigation.LocalAppGraph
import app.parley.navigation.ParleyNav
import app.parley.onboarding.OnboardingRoute
import app.parley.onboarding.OnboardingViewModel
import app.parley.player.PlayRequest
import app.parley.settings.AboutScreen
import app.parley.settings.GeminiCallsRoute
import app.parley.settings.GeminiCallsViewModel
import app.parley.settings.GeminiDialog
import app.parley.settings.GeminiKeyForm
import app.parley.settings.SettingsRoute
import app.parley.settings.SettingsViewModel
import app.parley.settings.WordsRoute
import app.parley.settings.WordsViewModel
import app.parley.ui.theme.ParleyTheme
import app.parley.updates.UpdateViewModel
import java.io.File
import java.time.Instant
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.performScrollToIndex
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/** Draws the screens with Android's real text and graphics code into build/screenshots, to be looked at. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenshotTest(private val variant: Variant) {
    data class Variant(val name: String, val qualifiers: String, val fontScale: Float = 1f, val dynamic: Boolean = false)

    init {
        RuntimeEnvironment.setQualifiers(variant.qualifiers)
        RuntimeEnvironment.setFontScale(variant.fontScale)
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(READ_MEDIA_AUDIO)
    }

    @get:Rule val compose = createComposeRule()
    private val hebrew = variant.name.startsWith("iw")
    private val graph by lazy {
        val language = if (hebrew) "he" else "en"
        FakeAppGraph(
            RuntimeEnvironment.getApplication(), MainScope(), SampleData.calls(language),
            Settings(onboardingDone = true, backupEnabled = true, callLanguages = setOf(language)), language,
        )
    }

    private fun show(content: @Composable () -> Unit) =
        compose.setContent { ParleyTheme(dynamicColor = variant.dynamic) { CompositionLocalProvider(LocalAppGraph provides graph, content = content) } }

    private fun shoot(name: String) {
        // The library searches on a background thread, so idle alone is not enough.
        Thread.sleep(400)
        compose.waitForIdle()
        // Sheets, menus and dialogs are windows of their own, and the last one is on top.
        val top = compose.onAllNodes(isRoot()).fetchSemanticsNodes().last()
        val file = File("build/screenshots/${variant.name}/$name.png").apply { parentFile!!.mkdirs() }
        compose.runOnUiThread {
            val window = (top.root as ViewRootForTest).view.rootView
            val image = Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888)
            window.draw(Canvas(image))
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun text(id: Int) = RuntimeEnvironment.getApplication().getString(id)
    private fun tapIcon(id: Int) { compose.onNodeWithContentDescription(text(id)).performClick() }

    private fun busy() {
        graph.transcription.state.value =
            TranscriptionState(TranscriptionJob("call-2.ogg", TranscriptionPhase.IDENTIFYING, 64), queued = 11)
        graph.backup.state.update { it.copy(running = true, done = 1, total = 3, uploads = mapOf("call-3.ogg" to 20)) }
    }

    @Test fun library() {
        busy()
        show { ParleyNav() }
        shoot("library")
        tapIcon(R.string.menu)
        shoot("library-menu")
    }

    @Test fun librarySearch() {
        show { ParleyNav() }
        compose.onNode(hasSetTextAction()).performTextInput(if (hebrew) "חמישי" else "Thursday")
        shoot("library-search")
    }

    @Test fun people() {
        graph.backup.state.update { it.copy(problem = BackupProblem.NEEDS_SIGN_IN) }
        graph.player.play(PlayRequest("call-1.ogg", "", if (hebrew) "נועה ברק" else "Emma Clarke", 94_000), 30_000)
        show { ParleyNav() }
        shoot("library-signed-out")
        compose.onNodeWithText(text(R.string.tab_people)).performClick()
        shoot("people")
    }

    @Test fun person() {
        val viewModel = PersonViewModel(graph, "0520000001")
        show {
            val state by viewModel.state.collectAsState()
            PersonScreen(state, {}, {})
        }
        shoot("person")
    }

    private val newVersion = AppUpdate(
        "0.2.0", "### New\n- Search by date\n- Share a part of a call\n\n### Fixed\n- Long names no longer push the time off the row", 21_400_000,
    )

    @Test fun updateInLibrary() {
        graph.updates.state.update { it.copy(update = newVersion, stage = UpdateStage.READY) }
        graph.updates.step = InstallStep.NeedsPermission(Intent())
        show { ParleyNav() }
        shoot("update-banner")
        compose.onNodeWithText(text(R.string.update_notes)).performClick()
        shoot("update-sheet-ready")
        compose.onAllNodesWithText(text(R.string.update_install)).onLast().performScrollTo().performClick()
        shoot("update-permission")
    }

    @Test fun updateInSettings() {
        graph.updates.state.update { it.copy(update = newVersion) }
        val viewModel = SettingsViewModel(graph)
        val updates = UpdateViewModel(graph)
        show { SettingsRoute(viewModel, updates, {}, {}, {}, {}) }
        Thread.sleep(400)
        compose.onNodeWithText(text(R.string.about_title)).performScrollTo()
        shoot("update-settings")
        compose.onNodeWithText(text(R.string.update_title)).performClick()
        shoot("update-sheet-available")
        graph.updates.state.update { it.copy(stage = UpdateStage.DOWNLOADING, percent = 45) }
        shoot("update-sheet-downloading")
        graph.updates.state.update { it.copy(stage = UpdateStage.AVAILABLE, problem = UpdateProblem.NOT_VERIFIED) }
        shoot("update-sheet-problem")
    }

    @Test fun updateNewest() {
        graph.updates.state.update { it.copy(lastCheckedAt = Instant.now().minusSeconds(86_400)) }
        val viewModel = SettingsViewModel(graph)
        val updates = UpdateViewModel(graph)
        show { SettingsRoute(viewModel, updates, {}, {}, {}, {}) }
        Thread.sleep(400)
        compose.onNodeWithText(text(R.string.about_title)).performScrollTo()
        shoot("update-newest")
    }

    @Test fun libraryOnHotspot() {
        graph.network.status.value = NetworkStatus(online = true, metered = true)
        show { ParleyNav() }
        shoot("library-hotspot")
    }

    @Test fun libraryBackgroundRestricted() {
        shadowOf(RuntimeEnvironment.getApplication().getSystemService(ActivityManager::class.java)).setBackgroundRestricted(true)
        show { ParleyNav() }
        shoot("library-background-restricted")
    }

    @Test fun freeUpChecking() {
        show { FreeUpScreen(FreeUpUiState(step = FreeUpStep.Checking(38, 120)), ConnectState(), FreeUpActions()) }
        shoot("free-up-checking")
    }

    @Test fun libraryEmpty() {
        graph.recordings.all.value = emptyList()
        graph.settings.settings.update { it.readingFrom(RecordingsFolder("Music/Calls", "1a2b-3c4d")) }
        show { ParleyNav() }
        shoot("library-empty")
    }

    @Test fun twoFolders() {
        graph.settings.settings.update { it.readingFrom(RecordingsFolder("Recordings/Call", "external_primary")) }
        val viewModel = SettingsViewModel(graph)
        val updates = UpdateViewModel(graph)
        show { SettingsRoute(viewModel, updates, {}, {}, {}, {}) }
        compose.waitUntil(5_000) { !viewModel.state.value.loading }
        compose.onNodeWithText(text(R.string.free_up_title)).performScrollTo()
        shoot("settings-two-folders")
    }

    @Test fun activity() {
        busy()
        graph.transcription.models.value = ModelState.Downloading(42_000_000, 100_598_125)
        val viewModel = ActivityViewModel(graph)
        show { ActivitySheet(viewModel) {} }
        shoot("activity")
    }

    @Test fun call() {
        graph.player.play(PlayRequest("call-1.ogg", "", if (hebrew) "נועה ברק" else "Emma Clarke", 94_000), 19_000)
        val viewModel = CallViewModel(graph, "call-1.ogg", SavedStateHandle())
        show { CallRoute(viewModel) {} }
        shoot("call")
        graph.transcription.geminiKeySet.value = true
        tapIcon(R.string.menu)
        shoot("call-menu")
    }

    @Test fun callOnItsSide() {
        RuntimeEnvironment.setQualifiers("+w800dp-h360dp-land")
        graph.player.play(PlayRequest("call-1.ogg", "", if (hebrew) "נועה ברק" else "Emma Clarke", 94_000), 19_000)
        val viewModel = CallViewModel(graph, "call-1.ogg", SavedStateHandle())
        show { CallRoute(viewModel) {} }
        shoot("call-landscape")
    }

    @Test fun callSearch() {
        val viewModel = CallViewModel(graph, "call-1.ogg", SavedStateHandle())
        show { CallRoute(viewModel) {} }
        viewModel.search(if (hebrew) "חמישי" else "Thursday")
        shoot("call-search")
    }

    @Test fun callOfflineUnknownVoices() {
        graph.network.status.value = NetworkStatus(online = false, metered = true)
        val transcript = graph.transcripts.all.value.getValue("call-6.ogg")
        val unnamed = transcript.copy(turns = transcript.turns.map { it.copy(speaker = Speaker.UNKNOWN) })
        graph.transcripts.all.update { it + ("call-6.ogg" to unnamed) }
        val viewModel = CallViewModel(graph, "call-6.ogg", SavedStateHandle())
        show { CallRoute(viewModel) {} }
        shoot("call-offline-unknown")
    }

    @Test fun callFailed() {
        val viewModel = CallViewModel(graph, "call-8.ogg", SavedStateHandle())
        show { CallRoute(viewModel) {} }
        shoot("call-failed")
    }

    @Test fun callWaiting() {
        graph.transcription.state.value = TranscriptionState(queued = 1)
        val viewModel = CallViewModel(graph, "call-3.ogg", SavedStateHandle())
        show { CallRoute(viewModel) {} }
        Thread.sleep(400)
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(6_000)
        shoot("call-waiting")
    }

    /** What every regular call looks like until the user's voice is known. */
    @Test fun callWhichOneIsMe() {
        val transcript = graph.transcripts.all.value.getValue("call-1.ogg")
        val voices = transcript.copy(turns = transcript.turns.map {
            it.copy(speaker = if (it.speaker == Speaker.OTHER) Speaker.VOICE_1 else Speaker.VOICE_2)
        })
        graph.transcripts.all.update { it + ("call-1.ogg" to voices) }
        graph.player.play(PlayRequest("call-1.ogg", "", if (hebrew) "נועה ברק" else "Emma Clarke", 94_000), 1_000)
        val viewModel = CallViewModel(graph, "call-1.ogg", SavedStateHandle())
        show { CallRoute(viewModel) {} }
        shoot("call-which-is-me")
    }

    private fun showCall(query: String? = null): CallViewModel {
        val viewModel = CallViewModel(graph, "call-1.ogg", SavedStateHandle(), query)
        show { CallRoute(viewModel) {} }
        Thread.sleep(400)
        compose.waitForIdle()
        return viewModel
    }

    private val firstLine get() = graph.transcripts.all.value.getValue("call-1.ogg").turns[0]
    private fun correct(viewModel: CallViewModel, text: String) = compose.runOnUiThread {
        viewModel.editing.begin(firstLine)
        viewModel.editing.type(text)
        viewModel.editing.save()
    }

    @Test fun correctLine() {
        val viewModel = showCall()
        compose.onNodeWithText(firstLine.text).performTouchInput { longClick() }
        shoot("line-menu")
        compose.onNodeWithText(text(R.string.correct_line)).performClick()
        shoot("line-editor")
        compose.runOnUiThread {
            viewModel.editing.type(if (hebrew) "היי, מה שלומך? רציתי לסגור איתך לגבי יום שישי." else "Hi, how are you? I wanted to settle Friday with you.")
            graph.transcripts.all.update { all ->
                val call = all.getValue("call-1.ogg")
                all + ("call-1.ogg" to call.copy(turns = call.turns.mapIndexed { i, t -> if (i == 0) t.copy(text = if (hebrew) "היי, מה נשמע?" else "Hi, how’s it going?") else t }))
            }
            viewModel.editing.save()
        }
        shoot("line-editor-changed")
    }

    @Test fun learnWords() {
        graph.words.existing = Occurrences(7, 4)
        val viewModel = showCall()
        // An abbreviation with gershayim or an apostrophe, and a word in the other script.
        correct(viewModel, if (hebrew) "היי, מה שלומך? רציתי לסגור איתך לגבי גב״ל Thursday." else "Hi, how are you? I wanted to settle O’Hara עם you.")
        shoot("learn-ask")
        compose.runOnUiThread { viewModel.editing.always(viewModel.editing.state.value.lessons[0].change) }
        shoot("learn-offer")
        compose.runOnUiThread {
            viewModel.editing.fixExisting(viewModel.editing.state.value.lessons[0].change)
            viewModel.editing.onlyHere(viewModel.editing.state.value.lessons[1].change)
        }
        shoot("learn-fixed")
        compose.runOnUiThread { viewModel.editing.closeLessons() }
        shoot("line-corrected")
        compose.onNodeWithContentDescription(text(R.string.menu)).performClick()
        compose.onNodeWithText(text(R.string.transcribe_again)).performClick()
        shoot("replace-corrections")
    }

    @Test fun correctingHint() {
        graph.hints.correctingLinesSeen = false
        showCall()
        shoot("correcting-hint")
    }

    @Test fun words() {
        val viewModel = WordsViewModel(graph)
        show { WordsRoute(viewModel) {} }
        shoot("words-empty")
        graph.words.all.value = listOf(
            LearnedWord(1, WordChange("גמל", "גב״ל"), Instant.now(), 12),
            LearnedWord(2, WordChange("ג׳ירה", "Jira"), Instant.now(), 1),
            LearnedWord(3, WordChange("בית קפה התחנה הישנה", "קפה התחנה"), Instant.now(), 0),
        )
        shoot("words")
    }

    @Test fun callGeminiFailed() {
        graph.transcription.state.value = TranscriptionState(failures = mapOf("call-1.ogg" to TranscriptionFailure.GEMINI_QUOTA))
        val viewModel = CallViewModel(graph, "call-1.ogg", SavedStateHandle())
        show { CallRoute(viewModel) {} }
        shoot("call-gemini-failed")
    }

    @Test fun callNeedsModel() {
        graph.transcription.models.value = ModelState.Missing
        graph.recordings.change("call-8.ogg") { it.copy(transcriptStatus = TranscriptStatus.NONE) }
        val viewModel = CallViewModel(graph, "call-8.ogg", SavedStateHandle())
        show { CallRoute(viewModel) {} }
        shoot("call-needs-model")
        graph.recordings.change("call-8.ogg") { it.copy(transcriptStatus = TranscriptStatus.QUEUED) }
        graph.transcription.models.value = ModelState.Downloading(42_000_000, 100_598_125)
        shoot("call-model-downloading")
    }

    @Test fun activityWaiting() {
        graph.transcription.state.value = TranscriptionState(queued = 4, waitingFor = WaitingFor.CHARGING)
        graph.network.status.value = NetworkStatus(online = true, metered = true)
        val viewModel = ActivityViewModel(graph)
        show { ActivitySheet(viewModel) {} }
        shoot("activity-waiting")
    }

    @Test fun libraryBackupOffNoAccess() {
        graph.settings.settings.update { it.copy(backupEnabled = false) }
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(READ_MEDIA_AUDIO)
        show { ParleyNav() }
        shoot("library-no-access")
    }

    @Test fun settings() {
        val viewModel = SettingsViewModel(graph)
        val updates = UpdateViewModel(graph)
        show { SettingsRoute(viewModel, updates, {}, {}, {}, {}) }
        shoot("settings")
        compose.onNodeWithText(text(R.string.gemini)).performScrollTo()
        shoot("settings-lower")
        compose.onNodeWithText(text(R.string.call_languages)).performScrollTo()
        shoot("settings-transcription")
        // With large text the row is partly under the title, where a tap would miss it.
        compose.onNodeWithText(text(R.string.call_languages)).performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText(languageName(if (hebrew) "en" else "he", RuntimeEnvironment.getApplication().resources.configuration.locales[0])).performScrollTo().performClick()
        shoot("settings-call-languages")
    }

    @Test fun languagesOfTheCalls() {
        graph.hints.languagesSeen = false
        show { ParleyNav() }
        shoot("library-languages")
    }

    @Test fun oneLanguage() {
        graph.settings.settings.update { it.copy(callLanguages = setOf("he", "en")) }
        val viewModel = CallViewModel(graph, "call-1.ogg", SavedStateHandle())
        show { CallRoute(viewModel) {} }
        compose.waitUntil(5_000) { viewModel.state.value.transcript != null }
        compose.waitForIdle()
        tapIcon(R.string.menu)
        shoot("call-menu-languages")
        compose.onNodeWithText(text(R.string.one_language)).performScrollTo().performClick()
        shoot("call-one-language")
    }

    @Test fun geminiCalls() {
        graph.transcription.geminiKeySet.value = true
        val people = runBlocking { graph.recordings.parties().first() }.take(2).map { it.key }.toSet()
        graph.settings.settings.update { it.copy(geminiEnabled = true, geminiRule = GeminiRule(people, CallLength.AT_LEAST, 10)) }
        val viewModel = GeminiCallsViewModel(graph)
        show { GeminiCallsRoute(viewModel) {} }
        shoot("gemini-calls")
        compose.onNode(hasScrollAction()).performScrollToIndex(3)
        shoot("gemini-calls-people")
    }

    @Test fun geminiCallsInSettings() {
        graph.transcription.geminiKeySet.value = true
        graph.settings.settings.update { it.copy(geminiEnabled = true, geminiRule = GeminiRule(setOf("a", "b"), CallLength.AT_LEAST, 10)) }
        val viewModel = SettingsViewModel(graph)
        val updates = UpdateViewModel(graph)
        show { SettingsRoute(viewModel, updates, {}, {}, {}, {}) }
        Thread.sleep(400)
        compose.onNodeWithText(text(R.string.gemini_remove_key)).performScrollTo()
        shoot("gemini-calls-setting")
    }

    @Test fun settingsDialogs() {
        val viewModel = SettingsViewModel(graph)
        val updates = UpdateViewModel(graph)
        show { SettingsRoute(viewModel, updates, {}, {}, {}, {}) }
        compose.onNodeWithText(text(R.string.disconnect)).performScrollTo().performClick()
        shoot("settings-disconnect")
    }

    @Test fun exportToFolder() {
        val viewModel = SettingsViewModel(graph)
        val updates = UpdateViewModel(graph)
        show { SettingsRoute(viewModel, updates, {}, {}, {}, {}) }
        Thread.sleep(400)
        compose.onNodeWithText(text(R.string.export_switch)).performScrollTo().performClick()
        shoot("export-ask")
        compose.onNodeWithText(text(R.string.cancel)).performClick()
        graph.exported.failure = { ExportProblem.NO_SPACE }
        runBlocking {
            graph.export.turnOn("content://folders/Transcripts", includeExisting = true)
            graph.export.run()
        }
        Thread.sleep(400)
        compose.onNodeWithText(text(R.string.export_stopped)).performScrollTo()
        compose.onNodeWithText(text(R.string.export_folder)).performScrollTo()
        shoot("export-problem")
    }

    @Test fun geminiFromDrive() {
        graph.transcription.geminiKeySet.value = true
        graph.settings.settings.update { it.copy(geminiEnabled = true) }
        val viewModel = SettingsViewModel(graph)
        val updates = UpdateViewModel(graph)
        show { SettingsRoute(viewModel, updates, {}, {}, {}, {}) }
        Thread.sleep(400)
        compose.onNodeWithText(text(R.string.gemini_drive)).performScrollTo()
        shoot("gemini-drive-setting")
        compose.onNodeWithText(text(R.string.gemini_drive)).performClick()
        shoot("gemini-drive-agree")
    }

    @Test fun geminiModel() {
        graph.transcription.geminiKeySet.value = true
        val listed = listOf(GeminiModel("gemini-3.8-flash", "Gemini 3.8 Flash"), GeminiModel("gemini-4-carbon", "Gemini 4 Carbon"))
        graph.transcription.geminiModels.value = GeminiModels(listed, refused = setOf("gemini-4-carbon"))
        graph.settings.settings.update { it.copy(geminiEnabled = true, geminiModel = "gemini-4-carbon") }
        val viewModel = SettingsViewModel(graph)
        val updates = UpdateViewModel(graph)
        show { SettingsRoute(viewModel, updates, {}, {}, {}, {}) }
        Thread.sleep(400)
        compose.onNodeWithText(text(R.string.gemini_model)).performScrollTo()
        shoot("gemini-model-setting")
        compose.onNodeWithText(text(R.string.gemini_model)).performClick()
        shoot("gemini-model-choice")
    }

    @Test fun geminiForOneCallInDrive() {
        graph.transcription.geminiKeySet.value = true
        graph.transcripts.all.update { all ->
            val call = all.getValue("call-6.ogg")
            all + ("call-6.ogg" to call.copy(turns = call.turns.mapIndexed { i, t -> if (i == 0) t.copy(original = "x") else t }))
        }
        val viewModel = CallViewModel(graph, "call-6.ogg", SavedStateHandle())
        show { CallRoute(viewModel) {} }
        Thread.sleep(400)
        compose.waitForIdle()
        tapIcon(R.string.menu)
        compose.onNodeWithText(text(R.string.improve_with_gemini)).performClick()
        shoot("gemini-drive-call")
    }

    /** Without its dialog: a text field in a dialog never comes to rest under Robolectric. */
    @Test fun geminiKeyForm() {
        val refused = GeminiDialog.Open(problem = GeminiKeyCheck.INVALID)
        show { Surface(Modifier.fillMaxSize()) { Box(Modifier.padding(24.dp)) { GeminiKeyForm(refused, "secret") {} } } }
        shoot("settings-gemini-key")
    }

    @Test fun settingsBackupContent() {
        graph.settings.settings.update { it.copy(backupContent = BackupContent.TRANSCRIPTS) }
        val viewModel = SettingsViewModel(graph)
        val updates = UpdateViewModel(graph)
        show { SettingsRoute(viewModel, updates, {}, {}, {}, {}) }
        shoot("settings-backup-transcripts")
        compose.onNodeWithText(text(R.string.backup_content)).performClick()
        shoot("settings-backup-content")
    }

    @Test fun settingsRestored() {
        graph.backup.state.update { it.copy(restore = RestoreState(done = 214, total = 214, restored = 211, damaged = 1, tooNew = 2, complete = true)) }
        val viewModel = SettingsViewModel(graph)
        val updates = UpdateViewModel(graph)
        show { SettingsRoute(viewModel, updates, {}, {}, {}, {}) }
        shoot("settings-restored")
    }

    @Test fun settingsBackupOff() {
        graph.settings.settings.update { it.copy(backupEnabled = false) }
        graph.backup.state.value = BackupState()
        val viewModel = SettingsViewModel(graph)
        val updates = UpdateViewModel(graph)
        show { SettingsRoute(viewModel, updates, {}, {}, {}, {}) }
        shoot("settings-backup-off")
    }

    @Test fun about() {
        show { AboutScreen {} }
        shoot("about")
    }

    @Test fun freeUp() {
        val viewModel = FreeUpViewModel(graph, SavedStateHandle())
        show { FreeUpRoute(viewModel) {} }
        shoot("free-up-nothing")
        viewModel.choose(FileAge.ANY)
        shoot("free-up")
    }

    @Test fun freeUpDone() {
        show { FreeUpScreen(FreeUpUiState(step = FreeUpStep.Done(1_240_000_000)), ConnectState(), FreeUpActions()) }
        shoot("free-up-done")
    }

    @Test fun onboarding() {
        graph.settings.settings.update { it.copy(backupEnabled = false) }
        graph.backup.state.value = BackupState()
        graph.transcription.models.value = ModelState.Missing
        graph.transcription.modelBytesOnPhone.value = 0
        val viewModel = OnboardingViewModel(graph, SavedStateHandle(), setOf(if (hebrew) "he" else "en"))
        show { OnboardingRoute(viewModel) }
        (1..5).forEach { page ->
            shoot("onboarding-$page")
            if (page == 2) {
                compose.onNodeWithText(text(R.string.call_languages)).performScrollTo()
                viewModel.setLanguages(setOf("en", "he"))
                shoot("onboarding-2-both")
            }
            if (page < 5) viewModel.next()
        }
    }

    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants() = listOf(
            Variant("en-light", "+en-notnight"), Variant("en-dark", "+en-night"),
            Variant("iw-light", "+iw-notnight"), Variant("iw-dark", "+iw-night"),
            Variant("iw-dynamic", "+iw-notnight", dynamic = true), Variant("en-dynamic-dark", "+en-night", dynamic = true),
            Variant("iw-large-text", "+iw-notnight", fontScale = 2f),
            // Its words are the longest.
            Variant("de-light", "+de-notnight"), Variant("de-large-text", "+de-notnight", fontScale = 2f),
        )
    }
}
