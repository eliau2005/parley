package app.parley.onboarding

import android.Manifest.permission.POST_NOTIFICATIONS
import android.Manifest.permission.READ_CALL_LOG
import android.Manifest.permission.READ_CONTACTS
import android.Manifest.permission.READ_MEDIA_AUDIO
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.parley.R
import app.parley.activity.ModelStatus
import app.parley.activity.sentence
import app.parley.backup.ConnectState
import app.parley.backup.ConsentLauncher
import app.parley.backup.attemptSentence
import app.parley.core.AppLanguage
import app.parley.core.CallLanguages
import app.parley.core.ModelState
import app.parley.core.Speaker
import app.parley.core.Turn
import app.parley.languages.LanguagePicker
import app.parley.languages.SeveralLanguagesNote
import app.parley.languages.languageNames
import app.parley.languages.screenLocale
import app.parley.settings.AppLanguageDialog
import app.parley.settings.SettingRow
import app.parley.settings.appLanguage
import app.parley.settings.appLanguageName
import app.parley.ui.common.HeroIcon
import app.parley.ui.common.HeroShapes
import app.parley.ui.common.LocalGroupPlace
import app.parley.ui.common.MainButton
import app.parley.ui.common.PrivacyLink
import app.parley.ui.common.QuietButton
import app.parley.ui.common.RecommendedBadge
import app.parley.ui.common.RowGroup
import app.parley.ui.common.VoiceRibbon
import app.parley.ui.common.WaveBar
import app.parley.ui.common.groupColors
import app.parley.ui.common.groupRowShapes
import app.parley.ui.common.rememberFormats
import app.parley.ui.theme.group
import app.parley.ui.theme.page

data class OnboardingActions(
    val next: () -> Unit = {},
    val askPermissions: () -> Unit = {},
    val openAppSettings: () -> Unit = {},
    val downloadModel: (allowMetered: Boolean) -> Unit = {},
    val cancelModelDownload: () -> Unit = {},
    val connect: () -> Unit = {},
    val setLanguages: (Set<String>) -> Unit = {},
    val setAppLanguage: (AppLanguage) -> Unit = {},
)

@Composable
fun OnboardingRoute(viewModel: OnboardingViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val connect by viewModel.connector.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var asked by rememberSaveable { mutableStateOf(false) }
    val granted = rememberGranted()
    val ask = rememberLauncherForActivityResult(RequestMultiplePermissions()) { asked = true }
    ConsentLauncher(viewModel.connector)
    BackHandler(state.step != OnboardingStep.WELCOME, viewModel::back)
    OnboardingScreen(
        state, connect, granted, asked,
        OnboardingActions(
            viewModel::next, { ask.launch((AllPermissions - granted).toTypedArray()) }, context::openAppSettings,
            viewModel::downloadModel, viewModel::cancelModelDownload, viewModel.connector::connect,
            viewModel::setLanguages, { context.appLanguage = it },
        ),
        context.appLanguage,
    )
}

/** [asked]: Android's permission dialogs were already shown, so what is still missing was refused. */
@Composable
fun OnboardingScreen(
    state: OnboardingUiState, connect: ConnectState, granted: Set<String>, asked: Boolean, actions: OnboardingActions,
    appLanguage: AppLanguage = AppLanguage.SYSTEM,
) {
    Scaffold(containerColor = MaterialTheme.colorScheme.page, contentWindowInsets = WindowInsets.safeDrawing) { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 520.dp).fillMaxSize().padding(horizontal = 24.dp)) {
                StepBar(state.step, Modifier.padding(vertical = 16.dp))
                AnimatedContent(state.step, Modifier.weight(1f), label = "step") { step ->
                    when (step) {
                        OnboardingStep.WELCOME -> Welcome(actions)
                        OnboardingStep.LANGUAGES -> Languages(state.languages, appLanguage, actions)
                        OnboardingStep.PERMISSIONS -> Permissions(granted, asked, actions)
                        OnboardingStep.MODEL -> Model(state, actions)
                        OnboardingStep.BACKUP -> Backup(state, connect, actions)
                    }
                }
            }
        }
    }
}

@Composable
private fun StepBar(step: OnboardingStep, modifier: Modifier) {
    val label = stringResource(R.string.step_of, step.ordinal + 1, OnboardingStep.entries.size)
    val done by animateFloatAsState((step.ordinal + 1f) / OnboardingStep.entries.size, MaterialTheme.motionScheme.slowSpatialSpec(), label = "steps")
    Box(modifier.clearAndSetSemantics { contentDescription = label }) { WaveBar((done * 100).toInt(), moving = step != OnboardingStep.entries.last()) }
}

/** Text that scrolls when the font is large, above buttons that never leave the screen. */
@Composable
private fun Page(title: String, text: String, hero: ImageVector?, shape: Shape, buttons: @Composable () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 16.dp)) {
            if (hero != null) HeroIcon(hero, shape, Modifier.padding(bottom = 24.dp), 112.dp)
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.displaySmallEmphasized)
            Spacer(Modifier.height(12.dp))
            Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(28.dp))
            content()
        }
        Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), Arrangement.spacedBy(8.dp)) { buttons() }
    }
}

private val BigButton = Modifier.fillMaxWidth().heightIn(min = 56.dp)

@Composable
private fun NextButton(onClick: () -> Unit, label: Int = R.string.next) = MainButton(onClick, BigButton) { Text(stringResource(label)) }

@Composable
private fun NotNow(onClick: () -> Unit) = QuietButton(onClick, BigButton) { Text(stringResource(R.string.not_now)) }

/** An invented call: the same picture the player draws under every real one. */
private val SampleCall = listOf(0 to 14, 17 to 30, 32 to 36, 38 to 58, 61 to 72, 74 to 79, 82 to 100)
    .mapIndexed { i, (from, to) -> Turn(from * 1000L, to * 1000L, if (i % 2 == 0) Speaker.OTHER else Speaker.ME, "") }

@Composable
private fun Welcome(actions: OnboardingActions) = Page(
    stringResource(R.string.welcome_title), stringResource(R.string.welcome_text), null, HeroShapes.cookie, { NextButton(actions.next, R.string.get_started) },
) {
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLargeIncreased, color = MaterialTheme.colorScheme.group) {
        Column(Modifier.clearAndSetSemantics { }.padding(24.dp), Arrangement.spacedBy(10.dp)) {
            SampleLine(stringResource(R.string.sample_other), mine = false)
            SampleLine(stringResource(R.string.sample_me), mine = true)
            VoiceRibbon(SampleCall, 100_000, 46_000, Modifier.padding(top = 18.dp).fillMaxWidth().height(56.dp))
        }
    }
    Spacer(Modifier.height(28.dp))
    Text(stringResource(R.string.welcome_recorder), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SampleLine(text: String, mine: Boolean) =
    Box(Modifier.fillMaxWidth(), if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        val scheme = MaterialTheme.colorScheme
        Text(
            text,
            Modifier.widthIn(max = 280.dp)
                .background(if (mine) scheme.primaryContainer else scheme.tertiaryContainer, MaterialTheme.shapes.largeIncreased)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            color = if (mine) scheme.onPrimaryContainer else scheme.onTertiaryContainer,
        )
    }

/** Two questions that have nothing to do with each other: what the app is written in, and what is spoken in the calls. */
@Composable
private fun Languages(selected: Set<String>, appLanguage: AppLanguage, actions: OnboardingActions) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    if (choosing) AppLanguageDialog(appLanguage, actions.setAppLanguage) { choosing = false }
    Page(stringResource(R.string.languages_title), stringResource(R.string.languages_text), null, HeroShapes.cookie, {
        MainButton(actions.next, BigButton, enabled = selected.isNotEmpty()) { Text(stringResource(R.string.next)) }
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.app_language), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMediumEmphasized)
            RowGroup {
                row { SettingRow(appLanguageName(appLanguage), null, { choosing = true }, Icons.Outlined.Language) { Text(stringResource(R.string.change), color = MaterialTheme.colorScheme.primary) } }
            }
            Text(stringResource(R.string.call_languages), Modifier.padding(top = 16.dp).semantics { heading() }, style = MaterialTheme.typography.titleMediumEmphasized)
            Text(stringResource(R.string.call_languages_text), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            LanguagePicker(selected, actions.setLanguages)
            if (selected.isNotEmpty()) Text(stringResource(R.string.languages_total, rememberFormats().size(CallLanguages.bytes(selected))),
                style = MaterialTheme.typography.bodyLarge)
            SeveralLanguagesNote(selected)
        }
    }
}

@Composable
private fun Permissions(granted: Set<String>, asked: Boolean, actions: OnboardingActions) {
    val missing = AllPermissions - granted
    Page(stringResource(R.string.permissions_title), stringResource(R.string.permissions_text), Icons.Outlined.Lock, HeroShapes.cookie, {
        when {
            missing.isEmpty() -> NextButton(actions.next)
            // Android does not show a refused question again, so the button leads to where it can still be changed.
            asked -> {
                NextButton(actions.next)
                QuietButton(actions.openAppSettings, BigButton) { Text(stringResource(R.string.open_app_settings)) }
            }
            else -> {
                NextButton(actions.askPermissions, R.string.allow_access)
                NotNow(actions.next)
            }
        }
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            RowGroup {
                row { PermissionRow(Icons.Outlined.AudioFile, R.string.permission_audio, R.string.permission_audio_why, READ_MEDIA_AUDIO in granted) }
                row { PermissionRow(Icons.Outlined.History, R.string.permission_call_log, R.string.permission_call_log_why, READ_CALL_LOG in granted) }
                row { PermissionRow(Icons.Outlined.Contacts, R.string.permission_contacts, R.string.permission_contacts_why, READ_CONTACTS in granted) }
                row {
                    PermissionRow(Icons.Outlined.Notifications, R.string.permission_notifications, R.string.permission_notifications_why,
                        POST_NOTIFICATIONS in granted)
                }
            }
            if (asked && READ_MEDIA_AUDIO in missing) Text(stringResource(R.string.permission_audio_denied),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun PermissionRow(icon: ImageVector, title: Int, why: Int, granted: Boolean) {
    val state = stringResource(if (granted) R.string.allowed else R.string.not_allowed)
    val (index, count) = LocalGroupPlace.current
    SegmentedListItem(
        groupRowShapes(index, count), Modifier.semantics(mergeDescendants = true) { stateDescription = state }, colors = groupColors(),
        verticalAlignment = Alignment.CenterVertically,
        leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
        supportingContent = { Text(stringResource(why)) },
        trailingContent = if (granted) ({ Icon(Icons.Filled.CheckCircle, null, tint = MaterialTheme.colorScheme.tertiary) }) else null,
    ) { Text(stringResource(title), style = MaterialTheme.typography.titleMediumEmphasized) }
}

@Composable
private fun Model(state: OnboardingUiState, actions: OnboardingActions) {
    var mobileData by rememberSaveable { mutableStateOf(false) }
    val model = state.activity.model
    val toDownload = model is ModelState.Missing || model is ModelState.Failed
    Page(stringResource(R.string.model_title), stringResource(R.string.model_text, languageNames(state.languages, screenLocale())), Icons.Outlined.GraphicEq, HeroShapes.clover, {
        if (toDownload) {
            MainButton({ actions.downloadModel(mobileData) }, BigButton) {
                Text(stringResource(R.string.download_model, rememberFormats().size(state.activity.modelBytesMissing)))
            }
            NotNow(actions.next)
        } else NextButton(actions.next)
    }) {
        Text(stringResource(R.string.model_voices), Modifier.padding(bottom = 20.dp), style = MaterialTheme.typography.bodyLarge)
        if (toDownload) {
            if (model is ModelState.Failed) Text(stringResource(model.sentence), color = MaterialTheme.colorScheme.error)
            Row(
                Modifier.fillMaxWidth().toggleable(mobileData, role = Role.Checkbox, onValueChange = { mobileData = it }).heightIn(min = 48.dp),
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
            ) {
                Checkbox(mobileData, onCheckedChange = null)
                Column {
                    Text(stringResource(R.string.also_mobile_data), style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.also_mobile_data_detail), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ModelStatus(state.activity, actions.downloadModel, actions.cancelModelDownload)
            if (model is ModelState.Downloading) Text(stringResource(R.string.model_continues),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Backup(state: OnboardingUiState, connect: ConnectState, actions: OnboardingActions) = Page(
    stringResource(R.string.backup_title), stringResource(R.string.backup_text), Icons.Outlined.CloudUpload, HeroShapes.sunny, {
        if (state.connected) NextButton(actions.next, R.string.finish) else {
            MainButton(actions.connect, BigButton, enabled = !connect.busy) {
                Text(stringResource(if (connect.busy) R.string.connecting else R.string.connect_drive))
            }
            QuietButton(actions.next, BigButton, enabled = !connect.busy) { Text(stringResource(R.string.not_now)) }
        }
    },
) {
    if (state.connected) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.CheckCircle, null, tint = MaterialTheme.colorScheme.tertiary)
        Text(stringResource(R.string.drive_connected), style = MaterialTheme.typography.titleMedium)
    } else Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        RecommendedBadge()
        listOf(R.string.backup_point_safe, R.string.backup_point_space, R.string.backup_point_private).forEach {
            Text(stringResource(it), style = MaterialTheme.typography.bodyLarge)
        }
        // Its label, not its invisible edge, lines up with the text above.
        PrivacyLink(Modifier.offset(x = (-12).dp))
        connect.problem?.let { Text(stringResource(it.attemptSentence), color = MaterialTheme.colorScheme.error) }
    }
}
