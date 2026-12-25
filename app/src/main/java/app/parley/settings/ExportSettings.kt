package app.parley.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.parley.R
import app.parley.export.ExportState
import app.parley.export.needsFolder
import app.parley.export.sentence
import app.parley.ui.common.QuietButton
import app.parley.ui.common.isolate

data class ExportActions(
    /** The user agreed; what is left is to choose the folder. */
    val turnOn: (includeExisting: Boolean) -> Unit = {},
    val turnOff: () -> Unit = {},
    val changeFolder: () -> Unit = {},
    val tryAgain: () -> Unit = {},
)

/** A copy of every transcript as a file, for other apps. */
@Composable
fun ExportGroup(state: ExportState, transcribed: Int, actions: ExportActions) {
    var asking by rememberSaveable { mutableStateOf(false) }
    if (asking) ExportDialog(transcribed, actions.turnOn) { asking = false }
    SettingsGroup(R.string.section_export) {
        val problem = state.problem
        if (problem != null) row {
            SettingRow(
                stringResource(R.string.export_stopped), stringResource(problem.sentence),
                if (problem.needsFolder) actions.changeFolder else actions.tryAgain,
                Icons.Outlined.ErrorOutline, titleColor = MaterialTheme.colorScheme.error,
            )
        }
        row {
            SwitchRow(
                stringResource(R.string.export_switch), stringResource(if (state.on) R.string.export_on_detail else R.string.export_off_detail),
                state.on, { on -> if (on) asking = true else actions.turnOff() }, Icons.Outlined.DataObject,
            )
        }
        if (state.on) row {
            val progress = state.progress
            SettingRow(
                stringResource(R.string.export_folder),
                listOfNotNull(
                    state.folderName?.let(::isolate),
                    progress?.let { stringResource(R.string.export_progress, it.done + 1, it.total) },
                ).joinToString("\n").ifEmpty { null },
                actions.changeFolder, Icons.Outlined.FolderOpen,
            )
        }
    }
}

/** Says who will be able to read the files, and asks once what to do with the transcripts there already are. */
@Composable
private fun ExportDialog(transcribed: Int, onConfirm: (includeExisting: Boolean) -> Unit, onDismiss: () -> Unit) {
    var includeExisting by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.export_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.export_text))
                if (transcribed > 0) Column(Modifier.selectableGroup()) {
                    Option(stringResource(R.string.export_new_only), !includeExisting) { includeExisting = false }
                    Option(pluralStringResource(R.plurals.export_existing_too, transcribed, transcribed), includeExisting) { includeExisting = true }
                }
            }
        },
        confirmButton = {
            QuietButton({ onDismiss(); onConfirm(includeExisting) }) { Text(stringResource(R.string.export_choose_folder)) }
        },
        dismissButton = { QuietButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Option(text: String, selected: Boolean, onSelect: () -> Unit) = Row(
    Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onSelect).heightIn(min = 48.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    RadioButton(selected, onClick = null)
    Text(text, color = MaterialTheme.colorScheme.onSurface)
}

/** Android's folder picker, opened at the folder in use, if any. Folders that live on a server are left out. */
class PickFolder : ActivityResultContract<String?, Uri?>() {
    override fun createIntent(context: Context, input: String?) = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        .addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
        )
        .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        .apply {
            input?.toUri()?.let {
                putExtra(
                    DocumentsContract.EXTRA_INITIAL_URI,
                    DocumentsContract.buildDocumentUriUsingTree(it, DocumentsContract.getTreeDocumentId(it)),
                )
            }
        }

    override fun parseResult(resultCode: Int, intent: Intent?) = intent?.data.takeIf { resultCode == Activity.RESULT_OK }
}
