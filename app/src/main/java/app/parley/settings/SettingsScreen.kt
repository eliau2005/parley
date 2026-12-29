package app.parley.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SignalCellularAlt
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.parley.R
import app.parley.activity.ActivityState
import app.parley.activity.BackupCount
import app.parley.activity.ModelStatus
import app.parley.activity.restoreText
import app.parley.activity.sentence
import app.parley.backup.ConnectState
import app.parley.backup.attemptSentence
import app.parley.core.AppLanguage
import app.parley.core.BackupContent
import app.parley.core.BackupProblem
import app.parley.core.ModelState
import app.parley.core.RecordingsFolder
import app.parley.core.ThemeMode
import app.parley.core.TranscribeWhen
import app.parley.core.VoiceprintInfo
import app.parley.folder.FolderActions
import app.parley.folder.folderName
import app.parley.languages.LanguagesDialog
import app.parley.languages.languageNames
import app.parley.languages.screenLocale
import app.parley.onboarding.permissionName
import app.parley.ui.common.ConfirmDialog
import app.parley.ui.common.ContentWidth
import app.parley.ui.common.GroupCell
import app.parley.ui.common.Loading
import app.parley.ui.common.PageScaffold
import app.parley.ui.common.PrivacyLink
import app.parley.ui.common.RecommendedBadge
import app.parley.ui.common.WaveRing
import app.parley.ui.common.isolate
import app.parley.ui.common.rememberFormats
import app.parley.ui.common.rememberToday
import app.parley.ui.theme.group
import app.parley.updates.UpdateActions
import app.parley.updates.UpdateUiState
import app.parley.updates.updateRows

data class SettingsActions(
    val back: () -> Unit = {},
    val setBackup: (Boolean) -> Unit = {},
    val signIn: () -> Unit = {},
    val backUpNow: () -> Unit = {},
    val setMetered: (Boolean) -> Unit = {},
    val setBackupContent: (BackupContent) -> Unit = {},
    val restore: () -> Unit = {},
    val openFolder: () -> Unit = {},
    val disconnect: () -> Unit = {},
    val freeUp: () -> Unit = {},
    val setTranscribeWhen: (TranscribeWhen) -> Unit = {},
    val downloadModel: (Boolean) -> Unit = {},
    val cancelModelDownload: () -> Unit = {},
    val deleteModel: () -> Unit = {},
    val setVoiceRecognition: (Boolean) -> Unit = {},
    val forgetVoices: () -> Unit = {},
    val connectGemini: () -> Unit = {},
    val geminiCalls: () -> Unit = {},
    val setGeminiFromDrive: (Boolean) -> Unit = {},
    val acceptGemini: (key: String) -> Unit = {},
    val closeGemini: () -> Unit = {},
    val removeGeminiKey: () -> Unit = {},
    val refreshGeminiModels: () -> Unit = {},
    val setGeminiModel: (id: String?) -> Unit = {},
    val setTheme: (ThemeMode) -> Unit = {},
    val setDynamicColor: (Boolean) -> Unit = {},
    val setLanguage: (AppLanguage) -> Unit = {},
    val setCallLanguages: (Set<String>) -> Unit = {},
    val about: () -> Unit = {},
    val words: () -> Unit = {},
    val allowPermissions: () -> Unit = {},
    val folder: FolderActions = FolderActions(),
)

private enum class Dialog { DISCONNECT, BACKUP_CONTENT, WHEN, DELETE_MODEL, FORGET_VOICES, REMOVE_KEY, GEMINI_MODEL, GEMINI_FROM_DRIVE, THEME, LANGUAGE, CALL_LANGUAGES }

@Composable
fun SettingsScreen(
    state: SettingsUiState,
    connect: ConnectState,
    language: AppLanguage,
    actions: SettingsActions,
    missingPermissions: List<String> = emptyList(),
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    updates: UpdateUiState = UpdateUiState(),
    updateActions: UpdateActions = UpdateActions(),
    exportActions: ExportActions = ExportActions(),
) {
    var dialog by rememberSaveable { mutableStateOf<Dialog?>(null) }

    PageScaffold(stringResource(R.string.settings_title), actions.back, snackbar) { insets ->
        if (state.loading) return@PageScaffold Loading()
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(insets), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = ContentWidth).padding(bottom = 24.dp)) {
                Backup(state, connect, actions) { dialog = it }
                if (missingPermissions.isNotEmpty()) SettingsGroup(null) {
                    row {
                        SettingRow(
                            stringResource(R.string.permissions_missing),
                            missingPermissions.map { stringResource(permissionName(it)) }.joinToString(), actions.allowPermissions,
                            Icons.Outlined.Lock,
                        )
                    }
                }
                SettingsGroup(R.string.section_storage) {
                    val folders = state.settings.recordingsFolders
                    folders.sortedBy { it.path }.forEach { folder ->
                        row { FolderRow(folder, canRemove = folders.size > 1, actions.folder) }
                    }
                    row {
                        SettingRow(stringResource(R.string.folder_add), stringResource(R.string.folder_add_detail), { actions.folder.choose(null) },
                            Icons.Outlined.CreateNewFolder)
                    }
                    if (RecordingsFolder.DEFAULT !in folders) row {
                        SettingRow(stringResource(R.string.folder_default), folderName(RecordingsFolder.DEFAULT), actions.folder.useDefault,
                            Icons.Outlined.RestartAlt)
                    }
                    row {
                        SettingRow(stringResource(R.string.free_up_title), stringResource(R.string.free_up_setting_detail), actions.freeUp,
                            Icons.Outlined.CleaningServices)
                    }
                }
                Transcription(state, actions) { dialog = it }
                ExportGroup(state.export, state.transcribed, exportActions)
                SettingsGroup(R.string.section_appearance) {
                    row {
                        SettingRow(stringResource(R.string.theme), stringResource(state.settings.theme.label), { dialog = Dialog.THEME },
                            Icons.Outlined.DarkMode)
                    }
                    row {
                        SwitchRow(stringResource(R.string.dynamic_color), stringResource(R.string.dynamic_color_detail),
                            state.settings.dynamicColor, actions.setDynamicColor, Icons.Outlined.Palette)
                    }
                    row {
                        SettingRow(stringResource(R.string.app_language), appLanguageName(language), { dialog = Dialog.LANGUAGE },
                            Icons.Outlined.Language)
                    }
                }
                SettingsGroup(R.string.section_about) {
                    updateRows(updates, updateActions)
                    row { SettingRow(stringResource(R.string.about_title), stringResource(R.string.about_detail), actions.about, Icons.Outlined.Info) }
                }
            }
        }
    }

    Dialogs(dialog, state, language, actions) { dialog = null }
    (state.geminiDialog as? GeminiDialog.Open)?.let { GeminiKeyDialog(it, actions.acceptGemini, actions.closeGemini) }
}

/** Tapping it chooses another folder in its place. */
@Composable
private fun FolderRow(folder: RecordingsFolder, canRemove: Boolean, actions: FolderActions) {
    val name = folderName(folder)
    SettingRow(
        stringResource(R.string.folder_title), name, { actions.choose(folder) }, Icons.Outlined.Folder,
        end = if (!canRemove) null else ({
            IconButton({ actions.remove(folder) }) { Icon(Icons.Outlined.Close, stringResource(R.string.folder_remove, name)) }
        }),
    )
}

@Composable
private fun Backup(state: SettingsUiState, connect: ConnectState, actions: SettingsActions, ask: (Dialog) -> Unit) {
    val on = state.settings.backupEnabled
    val backup = state.activity.backup
    val formats = rememberFormats()
    val today = rememberToday()
    BackupCard(state.activity, on, connect, actions.setBackup)
    if (!backup.connected) PrivacyLink(Modifier.padding(horizontal = 24.dp))
    SettingsGroup(null) {
        // Also while backup is off: the first run starts as soon as it is turned on.
        row {
            SettingRow(stringResource(R.string.backup_content), stringResource(state.settings.backupContent.label), { ask(Dialog.BACKUP_CONTENT) },
                Icons.Outlined.Checklist)
        }
        if (on) {
            if (backup.problem == BackupProblem.NEEDS_SIGN_IN) row {
                SettingRow(
                    stringResource(R.string.sign_in), stringResource(R.string.problem_sign_in), actions.signIn, Icons.Outlined.ErrorOutline,
                    !connect.busy, MaterialTheme.colorScheme.error,
                )
            }
            row {
                SettingRow(
                    stringResource(R.string.back_up_now),
                    when {
                        backup.running -> stringResource(R.string.status_backing_up, state.activity.backupPercent)
                        // Without this, pressing the button on mobile data would seem to do nothing.
                        state.activity.backupWaitsForWifi -> stringResource(R.string.starts_on_wifi)
                        backup.problem != null && backup.problem != BackupProblem.NEEDS_SIGN_IN -> stringResource(backup.problem!!.sentence)
                        backup.lastSuccessAt != null -> stringResource(R.string.last_backup, formats.dateTime(backup.lastSuccessAt!!, today))
                        else -> stringResource(R.string.never_backed_up)
                    },
                    actions.backUpNow, Icons.Outlined.CloudUpload, enabled = !backup.running && backup.connected,
                )
            }
            row {
                SwitchRow(stringResource(R.string.metered), stringResource(R.string.metered_detail), state.settings.backupOnMeteredNetwork,
                    actions.setMetered, Icons.Outlined.SignalCellularAlt)
            }
        }
        if (backup.connected) {
            row {
                SettingRow(stringResource(R.string.restore_title), restoreText(backup.restore), actions.restore, Icons.Outlined.CloudDownload,
                    enabled = backup.restore?.running != true)
            }
            row { SettingRow(stringResource(R.string.open_folder), onClick = actions.openFolder, icon = Icons.Outlined.FolderOpen) }
            row {
                SettingRow(stringResource(R.string.disconnect), backup.accountEmail?.let(::isolate), { ask(Dialog.DISCONNECT) },
                    Icons.Outlined.LinkOff)
            }
        }
    }
}

/** The one thing in Settings that matters most: whether the calls are safe, how many of them, and the switch for it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BackupCard(activity: ActivityState, on: Boolean, connect: ConnectState, setBackup: (Boolean) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val total = activity.backedUp + activity.notBackedUp
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), shape = MaterialTheme.shapes.extraLargeIncreased,
        color = if (on) scheme.primaryContainer else scheme.group, contentColor = if (on) scheme.onPrimaryContainer else scheme.onSurface,
    ) {
        Column(
            Modifier.toggleable(on, enabled = !connect.busy, role = Role.Switch, onValueChange = setBackup).padding(24.dp),
            Arrangement.spacedBy(16.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                FlowRow(Modifier.weight(1f), Arrangement.spacedBy(10.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    Text(stringResource(R.string.backup_switch), style = MaterialTheme.typography.titleLargeEmphasized)
                    if (!on) RecommendedBadge()
                }
                ThumbSwitch(on, enabled = !connect.busy)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                if (total > 0 && (!on || activity.backsUpRecordings)) Box(contentAlignment = Alignment.Center) {
                    WaveRing(activity.backedUp / total.toFloat(), activity.backup.running, size = 64.dp,
                        track = if (on) scheme.onPrimaryContainer.copy(alpha = 0.2f) else scheme.outlineVariant)
                    Icon(if (activity.notBackedUp == 0) Icons.Filled.Check else Icons.Outlined.CloudUpload, null, tint = scheme.primary)
                }
                Column(Modifier.weight(1f)) { BackupCount(activity, detailColor = LocalContentColor.current) }
            }
            Text(stringResource(if (connect.busy) R.string.connecting else activity.backupContent.why), style = MaterialTheme.typography.bodyMedium)
            connect.problem?.let {
                Text(stringResource(it.attemptSentence), style = MaterialTheme.typography.bodyMedium, color = scheme.error)
            }
        }
    }
}

@Composable
private fun Transcription(state: SettingsUiState, actions: SettingsActions, ask: (Dialog) -> Unit) = SettingsGroup(R.string.section_transcription) {
    val settings = state.settings
    row {
        SettingRow(stringResource(R.string.call_languages), languageNames(settings.callLanguages, screenLocale()), { ask(Dialog.CALL_LANGUAGES) },
            Icons.Outlined.Translate)
    }
    row {
        SettingRow(stringResource(R.string.transcribe_when), stringResource(settings.transcribeWhen.label), { ask(Dialog.WHEN) },
            Icons.Outlined.Schedule)
    }
    if (state.activity.model == ModelState.Ready) row {
        SettingRow(
            stringResource(R.string.speech_model), stringResource(R.string.model_ready, rememberFormats().size(state.activity.modelBytes)),
            { ask(Dialog.DELETE_MODEL) }, Icons.Outlined.GraphicEq,
        ) { RowAction(R.string.delete) }
    } else row {
        GroupCell {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.speech_model), style = MaterialTheme.typography.bodyLarge)
                ModelStatus(state.activity, actions.downloadModel, actions.cancelModelDownload)
            }
        }
    }
    row {
        SwitchRow(stringResource(R.string.voice_recognition), stringResource(R.string.voice_recognition_detail),
            settings.voiceRecognition, actions.setVoiceRecognition, Icons.Outlined.RecordVoiceOver)
    }
    row { VoicesRow(state.voices) { ask(Dialog.FORGET_VOICES) } }
    row {
        SettingRow(
            stringResource(R.string.words_title),
            if (state.learnedWords == 0) stringResource(R.string.words_none)
            else pluralStringResource(R.plurals.words_count, state.learnedWords, state.learnedWords),
            actions.words, Icons.Outlined.EditNote,
        )
    }
    row {
        if (state.geminiKeySet) SettingRow(stringResource(R.string.gemini_calls), geminiCallsSummary(settings), actions.geminiCalls, Icons.Outlined.AutoAwesome)
        else SettingRow(stringResource(R.string.gemini), stringResource(R.string.gemini_detail), actions.connectGemini, Icons.Outlined.AutoAwesome)
    }
    if (settings.geminiEnabled && state.geminiKeySet) row {
        SwitchRow(stringResource(R.string.gemini_drive), stringResource(R.string.gemini_drive_detail), settings.geminiFromDrive,
            { on -> if (on) ask(Dialog.GEMINI_FROM_DRIVE) else actions.setGeminiFromDrive(false) }, Icons.Outlined.CloudDownload)
    }
    if (state.geminiKeySet) row {
        GeminiModelRow(state) {
            actions.refreshGeminiModels()
            ask(Dialog.GEMINI_MODEL)
        }
    }
    if (state.geminiKeySet) row {
        SettingRow(stringResource(R.string.gemini_remove_key), stringResource(R.string.gemini_key_stored), { ask(Dialog.REMOVE_KEY) },
            Icons.Outlined.Key)
    }
}

@Composable
private fun VoicesRow(voices: VoiceprintInfo, onForget: () -> Unit) {
    val known = voices.ownerLearned || voices.contacts > 0
    val contacts = pluralStringResource(R.plurals.voices_contacts, voices.contacts, voices.contacts)
    SettingRow(
        stringResource(R.string.voices_learned),
        when {
            !known -> stringResource(R.string.voices_none)
            voices.ownerLearned && voices.contacts > 0 -> stringResource(R.string.voices_you_and, contacts)
            voices.ownerLearned -> stringResource(R.string.voices_you)
            else -> contacts
        },
        onForget.takeIf { known }, Icons.Outlined.Groups, end = if (known) ({ RowAction(R.string.forget) }) else null,
    )
}

@Composable
private fun RowAction(label: Int) =
    Text(stringResource(label), style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.primary)

@Composable
private fun Dialogs(dialog: Dialog?, state: SettingsUiState, language: AppLanguage, actions: SettingsActions, close: () -> Unit) {
    when (dialog) {
        null -> Unit
        Dialog.DISCONNECT -> ConfirmDialog(
            stringResource(R.string.disconnect_title),
            listOfNotNull(
                stringResource(R.string.disconnect_text),
                if (state.cloudOnly == 0) null else pluralStringResource(R.plurals.disconnect_warning, state.cloudOnly, state.cloudOnly),
            ).joinToString("\n\n"),
            stringResource(R.string.disconnect), actions.disconnect, close,
        )
        Dialog.BACKUP_CONTENT -> ChoiceDialog(
            stringResource(R.string.backup_content),
            BackupContent.entries.map { Choice(it, stringResource(it.label), stringResource(it.detail)) },
            state.settings.backupContent, actions.setBackupContent, close,
        )
        Dialog.DELETE_MODEL -> ConfirmDialog(stringResource(R.string.delete_model_title), stringResource(R.string.delete_model_text),
            stringResource(R.string.delete), actions.deleteModel, close)
        Dialog.FORGET_VOICES -> ConfirmDialog(stringResource(R.string.forget_title), stringResource(R.string.forget_text),
            stringResource(R.string.forget), actions.forgetVoices, close)
        Dialog.REMOVE_KEY -> ConfirmDialog(stringResource(R.string.gemini_remove_key), stringResource(R.string.gemini_remove_text),
            stringResource(R.string.remove), actions.removeGeminiKey, close)
        Dialog.GEMINI_MODEL -> GeminiModelDialog(state, actions.setGeminiModel, close)
        Dialog.GEMINI_FROM_DRIVE -> ConfirmDialog(
            stringResource(R.string.gemini_drive_title), stringResource(R.string.gemini_drive_text),
            stringResource(R.string.gemini_accept), { actions.setGeminiFromDrive(true) }, close,
        )
        Dialog.WHEN -> ChoiceDialog(
            stringResource(R.string.transcribe_when),
            TranscribeWhen.entries.map { Choice(it, stringResource(it.label), stringResource(it.detail)) },
            state.settings.transcribeWhen, actions.setTranscribeWhen, close,
        )
        Dialog.THEME -> ChoiceDialog(stringResource(R.string.theme), ThemeMode.entries.map { Choice(it, stringResource(it.label)) },
            state.settings.theme, actions.setTheme, close)
        Dialog.LANGUAGE -> AppLanguageDialog(language, actions.setLanguage, close)
        Dialog.CALL_LANGUAGES -> LanguagesDialog(state.settings.callLanguages, state.activity.model == ModelState.Ready, actions.setCallLanguages, close)
    }
}

private val BackupContent.label: Int
    get() = when (this) {
        BackupContent.RECORDINGS -> R.string.backup_recordings
        BackupContent.TRANSCRIPTS -> R.string.backup_transcripts
        BackupContent.BOTH -> R.string.backup_both
    }

private val BackupContent.detail: Int
    get() = when (this) {
        BackupContent.RECORDINGS -> R.string.backup_recordings_detail
        BackupContent.TRANSCRIPTS -> R.string.backup_transcripts_detail
        BackupContent.BOTH -> R.string.backup_both_detail
    }

private val BackupContent.why: Int
    get() = when (this) {
        BackupContent.RECORDINGS -> R.string.backup_why
        BackupContent.TRANSCRIPTS -> R.string.backup_why_transcripts
        BackupContent.BOTH -> R.string.backup_why_both
    }

private val ThemeMode.label: Int
    get() = when (this) {
        ThemeMode.SYSTEM -> R.string.theme_system
        ThemeMode.LIGHT -> R.string.theme_light
        ThemeMode.DARK -> R.string.theme_dark
    }

private val TranscribeWhen.label: Int
    get() = when (this) {
        TranscribeWhen.AFTER_CALL -> R.string.when_after_call
        TranscribeWhen.WHILE_CHARGING -> R.string.when_charging
        TranscribeWhen.MANUAL -> R.string.when_manual
    }

private val TranscribeWhen.detail: Int
    get() = when (this) {
        TranscribeWhen.AFTER_CALL -> R.string.when_after_call_detail
        TranscribeWhen.WHILE_CHARGING -> R.string.when_charging_detail
        TranscribeWhen.MANUAL -> R.string.when_manual_detail
    }
