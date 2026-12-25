package app.parley.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.parley.R
import app.parley.ui.common.GroupScope
import app.parley.ui.common.LocalGroupPlace
import app.parley.ui.common.QuietButton
import app.parley.ui.common.RowGroup
import app.parley.ui.common.groupColors
import app.parley.ui.common.groupRowShapes
import app.parley.ui.common.groupSwitchShapes

@Composable
fun SettingsGroup(title: Int?, modifier: Modifier = Modifier, content: GroupScope.() -> Unit) {
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = if (title == null) 8.dp else 24.dp)) {
        if (title != null) Text(
            stringResource(title), Modifier.padding(horizontal = 12.dp).padding(bottom = 10.dp).semantics { heading() },
            style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.primary,
        )
        RowGroup(content = content)
    }
}

/** One row of a [SettingsGroup]. */
@Composable
fun SettingRow(
    title: String,
    detail: String? = null,
    onClick: (() -> Unit)? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    modifier: Modifier = Modifier,
    end: (@Composable () -> Unit)? = null,
) {
    val (index, count) = LocalGroupPlace.current
    val leading: (@Composable () -> Unit)? = icon?.let { { Icon(it, null) } }
    val supporting: (@Composable () -> Unit)? = detail?.let { { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
    // Only the title fades: the detail may be saying why the row is off.
    val text: @Composable () -> Unit = { Text(title, color = if (enabled) titleColor else titleColor.copy(alpha = 0.5f)) }
    if (onClick == null) SegmentedListItem(
        groupRowShapes(index, count), modifier, leadingContent = leading, supportingContent = supporting, trailingContent = end,
        verticalAlignment = Alignment.CenterVertically, colors = groupColors(), content = text,
    ) else SegmentedListItem(
        onClick, groupRowShapes(index, count), modifier, enabled = enabled, leadingContent = leading, supportingContent = supporting,
        trailingContent = end, verticalAlignment = Alignment.CenterVertically, colors = groupColors(), content = text,
    )
}

@Composable
fun SwitchRow(title: String, detail: String?, checked: Boolean, onChange: (Boolean) -> Unit, icon: ImageVector? = null) {
    val (index, count) = LocalGroupPlace.current
    // The colour stays: a switch says what is on, and a tinted row beside it would say "selected".
    val colors = groupColors()
    SegmentedListItem(
        checked, onChange, groupSwitchShapes(index, count), Modifier.semantics { role = Role.Switch },
        leadingContent = icon?.let { { Icon(it, null) } },
        supportingContent = detail?.let { { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
        trailingContent = { ThumbSwitch(checked) }, verticalAlignment = Alignment.CenterVertically,
        colors = colors.copy(selectedContainerColor = colors.containerColor, selectedContentColor = colors.contentColor,
            selectedLeadingContentColor = colors.leadingContentColor),
    ) { Text(title) }
}

/** Shows a check when on, so that on and off differ in more than colour and side. The row or card around it is pressed. */
@Composable
fun ThumbSwitch(checked: Boolean, enabled: Boolean = true) = Switch(
    checked, onCheckedChange = null, enabled = enabled,
    thumbContent = if (checked) ({ Icon(Icons.Filled.Check, null, Modifier.size(SwitchDefaults.IconSize)) }) else null,
)

@Composable
private fun RowText(title: String, detail: String?, color: Color, modifier: Modifier) = Column(modifier, Arrangement.spacedBy(2.dp)) {
    Text(title, style = MaterialTheme.typography.bodyLarge, color = color)
    if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

data class Choice<T>(val value: T, val title: String, val detail: String? = null)

/** Picking an option applies it and closes: there is nothing further to confirm. */
@Composable
fun <T> ChoiceDialog(
    title: String, choices: List<Choice<T>>, selected: T, onSelect: (T) -> Unit, onDismiss: () -> Unit,
    /** Below the options. */
    more: @Composable () -> Unit = {},
) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Column(Modifier.selectableGroup()) {
                choices.forEach { choice ->
                    Row(
                        Modifier.fillMaxWidth().selectable(choice.value == selected, role = Role.RadioButton) {
                            onDismiss()
                            onSelect(choice.value)
                        }.heightIn(min = 56.dp).padding(vertical = 8.dp),
                        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
                    ) {
                        RadioButton(choice.value == selected, onClick = null)
                        RowText(choice.title, choice.detail, MaterialTheme.colorScheme.onSurface, Modifier)
                    }
                }
            }
            more()
        }
    },
    confirmButton = {},
    dismissButton = { QuietButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
)
