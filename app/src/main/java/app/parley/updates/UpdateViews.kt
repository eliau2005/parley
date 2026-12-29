package app.parley.updates

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.parley.R
import app.parley.core.AppUpdate
import app.parley.core.UpdateProblem
import app.parley.core.UpdateStage
import app.parley.settings.SettingRow
import app.parley.settings.SwitchRow
import app.parley.ui.common.GroupScope
import app.parley.ui.common.HeroIcon
import app.parley.ui.common.HeroShapes
import app.parley.ui.common.MainButton
import app.parley.ui.common.NEWS_CHANNEL
import app.parley.ui.common.QuietButton
import app.parley.ui.common.SOURCE_PAGE
import app.parley.ui.common.TonalButton
import app.parley.ui.common.WaveBar
import app.parley.ui.common.ltr
import app.parley.ui.common.rememberFormats
import app.parley.ui.common.rememberToday
import app.parley.ui.theme.group

data class UpdateActions(
    val install: () -> Unit = {}, val openNotes: () -> Unit = {}, val close: () -> Unit = {},
    val mute: (Boolean) -> Unit = {},
    val checkNow: () -> Unit = {}, val setAutomatic: (Boolean) -> Unit = {},
)

/**
 * Floats over the library while there is a newer version: how to get it, where new versions are announced, and a request for a
 * star. Scrolls where the screen is too low for it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UpdateBanner(state: UpdateUiState, update: AppUpdate, actions: UpdateActions) {
    val links = LocalUriHandler.current
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHighest, shadowElevation = 6.dp,
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
            Row(Modifier.padding(start = 16.dp, end = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                HeroIcon(Icons.Outlined.SystemUpdate, HeroShapes.softCookie, size = 40.dp)
                Text(
                    stringResource(R.string.update_out, ltr(update.version)),
                    Modifier.weight(1f).padding(vertical = 8.dp).semantics { heading(); liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.titleMediumEmphasized,
                )
                IconButton(actions.close, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.Outlined.Close, stringResource(R.string.update_dismiss))
                }
            }
            FlowRow(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                // What is not downloaded yet is downloaded from the sheet, which also says how large it is.
                if (state.ready) {
                    InstallButton(state, actions.install) { click, enabled, label -> TonalButton(click, enabled = enabled) { Text(label) } }
                    QuietButton(actions.openNotes) { Text(stringResource(R.string.update_notes)) }
                } else TonalButton(actions.openNotes) { Text(stringResource(R.string.update_install)) }
                QuietButton({ links.openUri(NEWS_CHANNEL) }) { Text(stringResource(R.string.update_channel)) }
            }
            BannerLine(
                Modifier.clickable(role = Role.Button) { links.openUri(SOURCE_PAGE) }, stringResource(R.string.update_star),
            ) { Icon(Icons.Outlined.StarOutline, null, tint = MaterialTheme.colorScheme.primary) }
            BannerLine(
                Modifier.toggleable(state.muted, role = Role.Checkbox, onValueChange = actions.mute), stringResource(R.string.update_mute),
            ) { Checkbox(state.muted, onCheckedChange = null) }
        }
    }
}

@Composable
private fun BannerLine(action: Modifier, text: String, start: @Composable () -> Unit) = Row(
    Modifier.fillMaxWidth().then(action).heightIn(min = 48.dp).padding(horizontal = 24.dp, vertical = 8.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
) {
    start()
    Text(text, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun InstallButton(state: UpdateUiState, install: () -> Unit, button: @Composable (() -> Unit, Boolean, String) -> Unit) =
    button(install, !state.installing, stringResource(if (state.installing) R.string.update_preparing else R.string.update_install))

/** Two rows: what is known, with the one thing to do about it, and the switch for the daily check. */
fun GroupScope.updateRows(state: UpdateUiState, actions: UpdateActions) {
    if (!state.supported) return
    row {
        val now = state.now
        val busy = now.checking || now.stage == UpdateStage.DOWNLOADING
        // Asking again is the answer to a failed question; everything else about a known version is in the sheet.
        val askAgain = now.problem == UpdateProblem.NO_NETWORK || now.problem == UpdateProblem.RATE_LIMITED
        val act = if (now.update == null || askAgain && !state.ready) actions.checkNow else actions.openNotes
        SettingRow(
            stringResource(R.string.update_title), statusOf(state), act.takeUnless { busy }, Icons.Outlined.SystemUpdate,
            // The result of a check is said aloud; every percent of a download is not.
            modifier = if (now.stage == UpdateStage.DOWNLOADING) Modifier else Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    row {
        SwitchRow(stringResource(R.string.update_auto), stringResource(R.string.update_auto_detail), state.automatic,
            actions.setAutomatic, Icons.Outlined.Autorenew)
    }
}

@Composable
private fun statusOf(state: UpdateUiState): String {
    val now = state.now
    val update = now.update
    val problem = now.problem
    val formats = rememberFormats()
    return when {
        now.checking -> stringResource(R.string.update_checking)
        now.stage == UpdateStage.DOWNLOADING -> stringResource(R.string.update_downloading, now.percent)
        problem != null -> stringResource(problem.sentence)
        update != null && state.ready -> stringResource(R.string.update_ready, ltr(update.version))
        update != null -> stringResource(R.string.update_available, ltr(update.version), formats.size(update.sizeBytes))
        else -> {
            val checked = now.lastCheckedAt ?: return stringResource(R.string.update_never_checked)
            stringResource(R.string.update_newest) + "\n" +
                stringResource(R.string.update_checked, formats.dateTime(checked, rememberToday()))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdateSheet(state: UpdateUiState, install: () -> Unit, download: () -> Unit, close: () -> Unit) {
    val update = state.now.update ?: return
    ModalBottomSheet(
        close, containerColor = MaterialTheme.colorScheme.surfaceContainer,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()
                .padding(horizontal = 16.dp).padding(bottom = 16.dp),
            Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.padding(horizontal = 8.dp), Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.update_sheet_title, ltr(update.version)), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineSmallEmphasized)
                Text(rememberFormats().size(update.sizeBytes), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (update.notes.isNotBlank()) Surface(
                Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.group,
            ) { Notes(update.notes) }
            Text(stringResource(R.string.update_safe), Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodyMedium)
            NextStep(state, install, download)
        }
    }
}

@Composable
private fun NextStep(state: UpdateUiState, install: () -> Unit, download: () -> Unit) {
    val now = state.now
    Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(8.dp)) {
        now.problem?.let {
            Text(stringResource(it.sentence), Modifier.padding(horizontal = 8.dp), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium)
        }
        val wide = Modifier.fillMaxWidth().heightIn(min = 56.dp)
        when {
            state.ready -> InstallButton(state, install) { click, enabled, label -> MainButton(click, wide, enabled) { Text(label) } }
            now.stage == UpdateStage.DOWNLOADING -> {
                Text(stringResource(R.string.update_downloading, now.percent), Modifier.padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.bodyMedium)
                WaveBar(now.percent, Modifier.padding(horizontal = 8.dp))
            }
            // Downloading it again would not change that.
            now.problem == UpdateProblem.NEEDS_NEWER_ANDROID -> Unit
            else -> {
                MainButton(download, wide, enabled = !state.downloadAsked) { Text(stringResource(R.string.update_download_now)) }
                val next = if (state.downloadAsked) R.string.update_waits_connection else R.string.update_waits_wifi
                if (state.downloadAsked || state.downloadsByItself) Text(stringResource(next), Modifier.padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private sealed interface NoteLine { val text: String }
private data class Heading(override val text: String) : NoteLine
private data class Item(override val text: String) : NoteLine
private data class Plain(override val text: String) : NoteLine

private fun parseNotes(notes: String): List<NoteLine> = notes.lines().map(String::trim).filter(String::isNotEmpty).map {
    when {
        it.startsWith("#") -> Heading(it.trimStart('#').trim())
        it.startsWith("- ") -> Item(it.drop(2))
        else -> Plain(it)
    }
}

/** English in every language of the app, so always left to right. Links and other markup stay plain text. */
@Composable
private fun Notes(notes: String) = CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    Column(Modifier.padding(20.dp), Arrangement.spacedBy(8.dp)) {
        remember(notes) { parseNotes(notes) }.forEach { line ->
            when (line) {
                is Heading -> Text(line.text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmallEmphasized,
                    color = MaterialTheme.colorScheme.primary)
                is Item -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("•", Modifier.clearAndSetSemantics { })
                    Text(line.text)
                }
                is Plain -> Text(line.text)
            }
        }
    }
}

val UpdateProblem.sentence: Int
    get() = when (this) {
        UpdateProblem.NO_NETWORK -> R.string.update_problem_network
        UpdateProblem.RATE_LIMITED -> R.string.update_problem_later
        UpdateProblem.NOT_VERIFIED -> R.string.update_problem_verify
        UpdateProblem.NEEDS_NEWER_ANDROID -> R.string.update_problem_android
        UpdateProblem.NO_SPACE -> R.string.update_problem_space
        UpdateProblem.INSTALL_FAILED -> R.string.update_problem_install
        UpdateProblem.OTHER -> R.string.update_problem_other
    }
