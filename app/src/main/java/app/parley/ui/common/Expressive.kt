package app.parley.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ListItemColors
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.ToggleButtonShapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.parley.ui.theme.group

// ---------------------------------------------------------------- groups of rows

private val Outer = 24.dp
private val Inner = 6.dp
private val Pressed = RoundedCornerShape(Outer)
val GroupGap = 2.dp

/** Rows of one group touch with small corners and end with large ones, so where a group begins and ends is seen at once. */
private enum class Place(val shape: RoundedCornerShape) {
    ONLY(RoundedCornerShape(Outer)),
    FIRST(RoundedCornerShape(Outer, Outer, Inner, Inner)),
    MIDDLE(RoundedCornerShape(Inner)),
    LAST(RoundedCornerShape(Inner, Inner, Outer, Outer)),
}

private fun place(index: Int, count: Int) = when {
    count == 1 -> Place.ONLY
    index == 0 -> Place.FIRST
    index == count - 1 -> Place.LAST
    else -> Place.MIDDLE
}

fun groupShape(index: Int, count: Int): Shape = place(index, count).shape

private val RowShapes = Place.entries.associateWith { ListItemShapes(it.shape, Pressed, Pressed, Pressed, it.shape, Pressed) }

private val SteadyShapes = Place.entries.associateWith { ListItemShapes(it.shape, it.shape, Pressed, Pressed, it.shape, Pressed) }

/** For a row that can be on or off: being on is said by its switch, and must not take it out of the group. */
fun groupSwitchShapes(index: Int, count: Int): ListItemShapes = SteadyShapes.getValue(place(index, count))

/** The same for Material's list items: a pressed row rounds itself out of the group. */
fun groupRowShapes(index: Int, count: Int): ListItemShapes = RowShapes.getValue(place(index, count))

@Composable
fun groupColors(): ListItemColors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.group)

/** The index of a row in its [RowGroup], and how many rows the group has. */
val LocalGroupPlace = compositionLocalOf { 0 to 1 }

class GroupScope {
    internal val rows = mutableListOf<@Composable () -> Unit>()
    fun row(content: @Composable () -> Unit) { rows += content }
}

/** Collects its rows first, because a row's corners depend on how many there are. */
@Composable
fun RowGroup(modifier: Modifier = Modifier, content: GroupScope.() -> Unit) {
    val rows = GroupScope().apply(content).rows
    Column(modifier.fillMaxWidth(), Arrangement.spacedBy(GroupGap)) {
        rows.forEachIndexed { index, row -> CompositionLocalProvider(LocalGroupPlace provides (index to rows.size)) { row() } }
    }
}

/** A row of a group that holds something other than a list item. */
@Composable
fun GroupCell(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val (index, count) = LocalGroupPlace.current
    Surface(modifier.fillMaxWidth(), shape = groupShape(index, count), color = MaterialTheme.colorScheme.group, content = content)
}

// ---------------------------------------------------------------- one choice of a few

/**
 * Connected buttons of which one is selected; the selected one is round. With very large text three of them would each be a
 * few letters wide, so they then stand under one another.
 */
@Composable
fun <T> ChoiceButtons(
    choices: List<T>, selectedChoice: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    label: @Composable (T) -> String,
) {
    val stacked = LocalDensity.current.fontScale > 1.3f && choices.size > 2

    @Composable
    fun Choice(index: Int, choice: T, choiceModifier: Modifier) = ToggleButton(
        choice == selectedChoice, { onSelect(choice) }, choiceModifier.heightIn(min = 48.dp).semantics {
            role = Role.RadioButton
            selected = choice == selectedChoice
        },
        enabled = enabled,
        shapes = when {
            stacked -> ToggleButtonShapes(ToggleButtonDefaults.checkedShape, ToggleButtonDefaults.pressedShape, CircleShape)
            index == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
            index == choices.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
        },
        colors = ToggleButtonDefaults.colors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ),
    ) {
        Text(label(choice), textAlign = TextAlign.Center,
            style = if (choice == selectedChoice) MaterialTheme.typography.labelLargeEmphasized else MaterialTheme.typography.labelLarge)
    }

    if (stacked) Column(modifier.fillMaxWidth().selectableGroup(), Arrangement.spacedBy(4.dp)) {
        choices.forEachIndexed { index, choice -> Choice(index, choice, Modifier.fillMaxWidth()) }
    } else Row(
        modifier.fillMaxWidth().selectableGroup(), Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        Alignment.CenterVertically,
    ) { choices.forEachIndexed { index, choice -> Choice(index, choice, Modifier.weight(1f)) } }
}

// ---------------------------------------------------------------- buttons that answer a press with their shape

@Composable
fun MainButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    Button(onClick, ButtonDefaults.shapes(), modifier.defaultMinSize(88.dp, 48.dp), enabled, content = content)

@Composable
fun TonalButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    FilledTonalButton(onClick, ButtonDefaults.shapes(), modifier.defaultMinSize(88.dp, 48.dp), enabled, content = content)

@Composable
fun OutlineButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    OutlinedButton(onClick, ButtonDefaults.shapes(), modifier.defaultMinSize(88.dp, 48.dp), enabled, content = content)

@Composable
fun QuietButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    TextButton(onClick, ButtonDefaults.shapes(), modifier.heightIn(min = 48.dp), enabled, content = content)
